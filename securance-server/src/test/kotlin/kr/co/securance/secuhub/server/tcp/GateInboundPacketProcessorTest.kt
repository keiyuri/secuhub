package kr.co.securance.secuhub.server.tcp

import kotlinx.coroutines.Dispatchers
import kr.co.securance.secuhub.protocol.SpeedFlapGateProtocolCodec
import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import kr.co.securance.secuhub.protocol.SpeedGatePacketCodec
import kr.co.securance.secuhub.server.connection.GateConnectionActor
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.db.GatePacketPersister
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class GateInboundPacketProcessorTest {

    private val states = mutableListOf<GateConnectionState>()

    private fun state(dtlIp: String) = GateConnectionState(
        dtlIp = dtlIp,
        gateTypeCode = 1,
        codec = SpeedFlapGateProtocolCodec(),
        connection = mock(Connection::class.java),
        outbound = mock(NettyOutbound::class.java),
        actor = GateConnectionActor(dtlIp, Dispatchers.Default, queueCapacity = 10),
        laneInfo = emptyList(),
    ).also { states += it }

    @AfterTest
    fun tearDown() = states.forEach { it.actor.close() }

    @Test
    fun `체크섬 오류 패킷은 게이트마다 1분에 정해진 건수만 저장한다`() {
        val persister = mock(GatePacketPersister::class.java)
        val processor = GateInboundPacketProcessor({ _, _ -> }, persister)
        val broken = SpeedGatePacketCodec.buildControlCommand(1, SpeedGateControlCommand.OPEN)
            .also { it[it.size - 4] = (it[it.size - 4] + 1).toByte() }
        val noisy = state("192.168.0.10")

        repeat(50) { processor.onChunkReceived(noisy, broken) }
        processor.onChunkReceived(state("192.168.0.11"), broken)

        val savedIps = mockingDetails(persister).invocations
            .filter { it.method.name == "persistChecksumFailure" }
            .map { it.arguments[0] as String }
        assertEquals(10, savedIps.count { it == "192.168.0.10" })
        assertEquals(1, savedIps.count { it == "192.168.0.11" }, "다른 게이트의 저장까지 막으면 안 된다")
    }
}
