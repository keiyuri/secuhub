package kr.co.securance.secuhub.server.db

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [GateDbWriteQueue.enqueue]가 큐 포화/종료로 작업을 드롭할 때 [GateDbWriteTask.onFailed]를
 * 반드시 호출하는지 검증한다.
 *
 * 호출하지 않으면 [kr.co.securance.secuhub.server.connection.GateConnectionState]가 낙관적으로
 * 갱신해 둔 `tb_net_state` 캐시가 되돌아가지 않아, 다음 동일 상태 패킷이 "변경 없음"으로
 * 오판되고 해당 레인은 반대 상태로 전이될 때까지 DB에 영영 반영되지 않는다(Codex adversarial
 * review에서 지적된 결함).
 */
class GateDbWriteQueueTest {

    @Test
    fun `드롭된 작업은 onFailed를 호출해 낙관적 캐시를 되돌린다`() {
        val queue = GateDbWriteQueue(shardCount = 1)
        // 채널을 닫아 이후 enqueue가 워커 드레인 없이 즉시 드롭되도록 강제한다.
        queue.shutdown()

        var executed = false
        var failedCalled = false
        queue.enqueue(
            GateDbWriteTask(
                partitionKey = "10.0.0.1",
                operationName = "test-drop",
                onFailed = { failedCalled = true },
            ) { executed = true },
        )

        assertTrue(failedCalled, "드롭된 작업은 onFailed가 호출되어야 한다")
        assertFalse(executed, "드롭된 작업의 execute는 실행되면 안 된다")
        assertTrue(queue.droppedCount() >= 1, "드롭 카운터가 올라가야 한다")
    }
}
