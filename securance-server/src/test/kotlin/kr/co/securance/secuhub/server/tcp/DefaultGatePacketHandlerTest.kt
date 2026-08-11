package kr.co.securance.secuhub.server.tcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kr.co.securance.secuhub.domain.entity.NetState
import kr.co.securance.secuhub.domain.entity.NetStateId
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.protocol.SpeedFlapGateProtocolCodec
import kr.co.securance.secuhub.protocol.SpeedGatePacketCodec
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.server.connection.GateConnectionActor
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.db.GateDbWriteQueue
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import java.util.Optional
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `GATE_STATUS`(0x4D) 수신 시 `tb_net_state` 갱신 동작 검증.
 *
 * 확인하는 것은 두 가지다.
 * 1. 레인 연결 여부를 레거시 `ClsPacketAnalyzer.IsNotConnected` 규칙대로 판정하는가
 *    (블록이 전부 0인 레인은 offline).
 * 2. 이전 상태와 같으면 DB 쓰기를 생략하고 **상태가 바뀔 때만** 기록하는가
 *    (레거시 `ClsQuartzJobNetCheck._lastStatusCache` 패턴).
 */
class DefaultGatePacketHandlerTest {

    private val codec = SpeedFlapGateProtocolCodec()
    private val dbWriteQueue = GateDbWriteQueue(shardCount = 1)

    /** 큐 워커가 실제로 실행한 `tb_net_state` 저장 내역 — (레인번호, 온라인여부). */
    private val savedStates = ConcurrentLinkedQueue<Pair<Int, Boolean>>()

    private val repository: NetStateRepository = mock(NetStateRepository::class.java).also { repo ->
        `when`(repo.findById(any())).thenReturn(Optional.empty())
        `when`(repo.save(any())).thenAnswer { invocation ->
            val entity = invocation.arguments[0] as NetState
            savedStates.add(entity.id.dtlLaneNo to (entity.dtlState == "Y"))
            entity
        }
    }

    // tb_gate_dtl 조회는 이 테스트의 관심사가 아니므로(연결 상태 전이만 검증) 항상 미등록으로 취급 —
    // loc_id/grp_id는 폴백값(0)으로 기록되지만 검증하는 것은 (레인번호, online) 쌍뿐이라 무관하다.
    private val gateDetailRepository: GateDetailRepository = mock(GateDetailRepository::class.java).also { repo ->
        // dtlIp는 Kotlin에서 non-null String으로 컴파일되므로 any()가 아니라 anyString()을 써야 한다
        // (any()는 null을 반환해 Kotlin의 파라미터 null 체크 인트린식에 바로 NPE가 난다).
        `when`(repo.findByDtlIpAndDtlLaneNo(anyString(), anyInt())).thenReturn(null)
    }

    private val registry = GateConnectionRegistryImpl(repository, gateDetailRepository, dbWriteQueue)
    private val handler = DefaultGatePacketHandler(registry)

    @AfterTest
    fun tearDown() {
        dbWriteQueue.shutdown()
    }

    /**
     * GATE_STATUS 응답 패킷을 만든다. [laneSensorBytes]는 레인별 센서 구간 첫 바이트로,
     * 0이면 "블록 전체가 0" = 미연결 레인이 된다.
     */
    private fun statusPacket(vararg laneSensorBytes: Byte): ByteArray {
        val laneCount = laneSensorBytes.size
        val dataInfo = ByteArray(SpeedGateProtocolConstants.DATA_INFO_LENGTH)
        dataInfo[dataInfo.size - 1] = laneCount.toByte() // LOCAL GATE LANE COUNT

        val laneBlocks = ByteArray(laneCount * SpeedGateProtocolConstants.STATUS_DATA_LENGTH)
        laneSensorBytes.forEachIndexed { idx, sensorByte ->
            val offset = idx * SpeedGateProtocolConstants.STATUS_DATA_LENGTH
            laneBlocks[offset] = (idx + 1).toByte() // GATE LANE NUMBER
            laneBlocks[offset + 10] = sensorByte // 센서 구간 첫 바이트
        }

        return SpeedGatePacketCodec.buildPacket(
            address = SpeedGatePacketCodec.buildAddress(comSlot = 1, controller = 1, deviceNumber = 1),
            // 장비 → 서버 상태 응답. ACK(0x07/0x08)로 만들면 핸들러가 곧바로 리턴하므로
            // 반드시 SEND_DATA(0x05)여야 상태 처리 분기를 탄다.
            command1 = SpeedGateProtocolConstants.Command1.SEND_DATA,
            command2 = SpeedGateProtocolConstants.Command2.READ,
            objectCode = SpeedGateProtocolConstants.ObjectCode.GATE_STATUS,
            dataInfoLength = SpeedGateProtocolConstants.DATA_INFO_LENGTH,
            dataCount = laneCount,
            dataLength = SpeedGateProtocolConstants.STATUS_DATA_LENGTH,
            payload = dataInfo + laneBlocks,
        )
    }

    private fun newState(dtlIp: String) = GateConnectionState(
        dtlIp = dtlIp,
        gateTypeCode = 1,
        codec = codec,
        connection = mock(Connection::class.java),
        outbound = mock(NettyOutbound::class.java),
        actor = GateConnectionActor(dtlIp, Dispatchers.Default, queueCapacity = 100),
    )

    private suspend fun handle(state: GateConnectionState, packet: ByteArray) {
        handler.handle(state, codec.decode(packet))
    }

    /** DB 쓰기 큐는 비동기라, 기대한 저장 건수에 도달할 때까지(또는 타임아웃까지) 기다린다. */
    private fun awaitSaves(expected: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (savedStates.size < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(
            savedStates.size >= expected,
            "저장 건수가 ${expected}건에 못 미칩니다: ${savedStates.toList()}",
        )
    }

    @Test
    fun `레인 블록이 전부 0이면 offline으로 기록한다`() = runBlocking {
        val state = newState("10.0.0.1")

        // 1번 레인은 정상 값, 2번 레인은 전부 0(장비 미연결).
        handle(state, statusPacket(0x01, 0x00))

        awaitSaves(2)
        assertEquals(listOf(1 to true, 2 to false), savedStates.toList().sortedBy { it.first })
    }

    @Test
    fun `정상 값을 가진 레인은 online으로 기록한다`() = runBlocking {
        val state = newState("10.0.0.2")

        handle(state, statusPacket(0x01, 0x02))

        awaitSaves(2)
        assertEquals(listOf(1 to true, 2 to true), savedStates.toList().sortedBy { it.first })
    }

    @Test
    fun `상태가 그대로면 두 번째 패킷부터는 DB에 쓰지 않는다`() = runBlocking {
        val state = newState("10.0.0.3")

        handle(state, statusPacket(0x01))
        awaitSaves(1)

        // 동일한 연결 상태의 패킷을 여러 번 더 받아도 추가 쓰기가 없어야 한다.
        repeat(3) { handle(state, statusPacket(0x01)) }
        Thread.sleep(300) // 혹시 큐에 들어갔다면 처리될 만큼의 여유

        assertEquals(listOf(1 to true), savedStates.toList())
    }

    @Test
    fun `연결 상태가 바뀐 레인만 다시 기록한다`() = runBlocking {
        val state = newState("10.0.0.4")

        // 1: online, 2: online
        handle(state, statusPacket(0x01, 0x01))
        awaitSaves(2)
        savedStates.clear()

        // 2번 레인만 미연결로 전이 — 1번은 그대로이므로 쓰기가 없어야 한다.
        handle(state, statusPacket(0x01, 0x00))
        awaitSaves(1)
        Thread.sleep(200)

        assertEquals(listOf(2 to false), savedStates.toList())

        // 다시 online으로 복귀하면 그때만 또 기록된다.
        savedStates.clear()
        handle(state, statusPacket(0x01, 0x01))
        awaitSaves(1)
        Thread.sleep(200)

        assertEquals(listOf(2 to true), savedStates.toList())
    }

    @Test
    fun `이전 패킷에는 있었지만 이번 패킷에 없는 레인은 offline으로 기록된다`() = runBlocking {
        val state = newState("10.0.0.6")

        // 1: online, 2: online
        handle(state, statusPacket(0x01, 0x01))
        awaitSaves(2)
        savedStates.clear()

        // 2번 레인이 이번 패킷에서 아예 빠짐(장비가 슬롯 자체를 보고하지 않음) —
        // 명시적으로 0x00을 받은 게 아니라도 offline으로 기록되어야 한다.
        handle(state, statusPacket(0x01))
        awaitSaves(1)
        Thread.sleep(200)

        assertEquals(listOf(2 to false), savedStates.toList())
    }

    @Test
    fun `기록되는 엔티티의 복합키에 레인 번호가 반영된다`() = runBlocking {
        val state = newState("10.0.0.5")

        handle(state, statusPacket(0x01, 0x01, 0x01))

        awaitSaves(3)
        assertEquals(listOf(1, 2, 3), savedStates.map { it.first }.sorted())
        assertEquals(
            NetStateId(dtlIp = "10.0.0.5", dtlLaneNo = 1, locId = 0, grpId = 0).dtlLaneNo,
            savedStates.first().first,
        )
    }
}
