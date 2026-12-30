package kr.co.securance.secuhub.config

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kr.co.securance.secuhub.server.connection.GateConnectionRegistry
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.db.GateDbWriteQueue
import kr.co.securance.secuhub.server.db.GateDbWriteTask
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GateMetricsTest {
    @Test
    fun `연결 수와 큐 적체와 저장 실패를 지표로 내보낸다`() {
        val connections = mock(GateConnectionRegistry::class.java)
        `when`(connections.allConnections()).thenReturn(listOf(mock(GateConnectionState::class.java)))
        val queue = GateDbWriteQueue(shardCount = 1)
        val meters = SimpleMeterRegistry()
        GateMetrics(queue, connections).bindTo(meters)
        val failed = CountDownLatch(1)
        queue.enqueue(
            GateDbWriteTask(partitionKey = "a", operationName = "FAIL", maxAttempts = 1, onDropOrFinalFailure = { failed.countDown() }) {
                error("저장 실패")
            },
        )
        assertTrue(failed.await(3, TimeUnit.SECONDS))

        assertEquals(1.0, meters.get("securance.gate.connections").gauge().value())
        assertEquals(0.0, meters.get("securance.db.write.pending").gauge().value())
        assertEquals(1.0, meters.get("securance.db.write.failed").functionCounter().count())
        assertEquals(0.0, meters.get("securance.db.write.dropped").functionCounter().count())
        assertEquals(0.0, meters.get("securance.db.write.fallback.discarded").functionCounter().count())
        queue.shutdown()
    }
}
