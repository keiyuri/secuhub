package kr.co.securance.secuhub.server.control

import kotlinx.coroutines.Dispatchers
import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.domain.entity.DataSend
import kr.co.securance.secuhub.domain.entity.OprStatus
import kr.co.securance.secuhub.domain.entity.OprStatusId
import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import kr.co.securance.secuhub.protocol.GateLastMode
import kr.co.securance.secuhub.protocol.GateProtocolCodecRegistry
import kr.co.securance.secuhub.protocol.ResetLayout
import kr.co.securance.secuhub.protocol.SpeedFlapGateProtocolCodec
import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.server.config.ServerModeConfig
import kr.co.securance.secuhub.server.connection.GateConnectionActor
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.db.GateDbWriteQueue
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 리셋 패킷에 실을 마지막 보고 모드 조회([GateLastModeLookup]) 검증. */
class GateLastModeLookupTest {

    private val ip = "192.168.0.10"
    private val codec = SpeedFlapGateProtocolCodec()
    private val repository = mock(OprStatusRepository::class.java)
    private val registry = GateConnectionRegistryImpl(
        mock(NetStateRepository::class.java), GateDbWriteQueue(shardCount = 1), mock(GateDetailRepository::class.java), ServerModeConfig(),
    )
    private val lookup = GateLastModeLookup(registry, repository, ServerModeConfig())

    private fun connect(status: ByteArray?) = registry.register(
        GateConnectionState(
            dtlIp = ip, gateTypeCode = 1, codec = codec, connection = mock(Connection::class.java),
            outbound = mock(NettyOutbound::class.java), actor = GateConnectionActor(ip, Dispatchers.Default, queueCapacity = 10),
            laneInfo = emptyList(),
        ).also { it.lastStatusPacket = status },
    )

    /** 레인마다 (운영 모드, 보안 모드)를 실은 상태 패킷. */
    private fun status(vararg modes: Pair<Int, Int>): ByteArray {
        val start = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
        val size = SpeedGateProtocolConstants.STATUS_DATA_LENGTH
        val packet = ByteArray(start + size * modes.size + SpeedGateProtocolConstants.TAIL_LENGTH)
        packet[start - 1] = modes.size.toByte()
        modes.forEachIndexed { i, (user, security) ->
            packet[start + i * size] = (i + 1).toByte()
            packet[start + i * size + 2] = user.toByte()
            packet[start + i * size + 3] = security.toByte()
        }
        return packet
    }

    private fun stored(userMode: String?, securityMode: String?) {
        `when`(repository.findFirstByIdDtlIpAndIdDtlLaneNoAndUseYnOrderByIdOprDateDescIdOprSeqDesc(ip, 1, "Y"))
            .thenReturn(OprStatus(OprStatusId("202612240900", 1, ip, 1), userMode = userMode, securityMode = securityMode))
    }

    @Test
    fun `연결된 장비는 마지막 상태 패킷에서 레인별 모드를 읽는다`() {
        connect(status(0x01 to 1, 0x06 to 3))

        assertEquals(GateLastMode(0x06, 3), lookup.find(ip, 2))
        verifyNoInteractions(repository)
    }

    @Test
    fun `상태 패킷이 없거나 레인이 분리됐으면 저장된 최신 상태를 쓴다`() {
        stored("7", "4")
        assertEquals(GateLastMode(7, 4), lookup.find(ip, 1))

        connect(status(0 to 0))
        assertEquals(GateLastMode(7, 4), lookup.find(ip, 1))
    }

    @Test
    fun `장비가 방금 보고한 값과 저장된 값을 구분한다`() {
        stored("7", "4")
        assertEquals(GateLastModeLookup.Reading(GateLastMode(7, 4), live = false), lookup.read(ip, 1))

        connect(status(0x06 to 3))
        assertEquals(GateLastModeLookup.Reading(GateLastMode(6, 3), live = true), lookup.read(ip, 1))
    }

    @Test
    fun `모드를 알 수 없거나 조회에 실패하면 null이라 리셋은 계속 보낼 수 있다`() {
        assertNull(lookup.find(ip, 1))
        stored("", "1")
        assertNull(lookup.find(ip, 1))
        `when`(repository.findFirstByIdDtlIpAndIdDtlLaneNoAndUseYnOrderByIdOprDateDescIdOprSeqDesc(ip, 1, "Y"))
            .thenThrow(IllegalStateException("DB 오류"))
        assertNull(lookup.find(ip, 1))
    }

    @Test
    fun `접수한 리셋 명령에는 모드를 싣고 다른 명령은 조회하지 않는다`() {
        stored("6", "2")
        val sends = mock(DataSendRepository::class.java)
        val service = QueuedGateControlService(registry, sends, GateProtocolCodecRegistry(listOf(codec)), lookup, mock(GateDetailRepository::class.java))

        service.send(GateControlRequest(ip, 1, SpeedGateControlCommand.OPEN))
        verifyNoInteractions(repository)
        service.send(GateControlRequest(ip, 1, SpeedGateControlCommand.RESET_MOTOR))

        val captor = ArgumentCaptor.forClass(DataSend::class.java)
        verify(sends, org.mockito.Mockito.times(2)).save(captor.capture())
        val body = HexCodec.fromHex(captor.value.sndRaw).drop(SpeedGateProtocolConstants.HEADER_LENGTH)
        assertEquals(listOf<Byte>(6, 2), body.subList(1, 3))
    }

    @Test
    fun `리셋 명령은 설정한 배치로 만든다`() {
        val request = GateControlRequest(ip, 1, SpeedGateControlCommand.RESET_MOTOR)
        for ((layout, expected) in mapOf(
            ResetLayout.LEGACY to listOf<Byte>(4, 0, 0, 0),
            ResetLayout.SPEC to listOf<Byte>(0, 0, 1, 1),
        )) {
            val payload = GateLastModeLookup(registry, repository, ServerModeConfig(resetLayout = layout)).payloadOf(request)
            val body = codec.buildControlCommand(1, payload).drop(SpeedGateProtocolConstants.HEADER_LENGTH)
            assertEquals(expected, body.subList(20, 24), "$layout")
        }
    }
}
