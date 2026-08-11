package kr.co.securance.secuhub.server.db

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

/** 파티셔닝 큐에 넣을 작업 하나. [partitionKey](디바이스 IP)로 같은 디바이스의 쓰기 순서를 보장한다. */
data class GateDbWriteTask(
    val partitionKey: String,
    val operationName: String,
    val maxAttempts: Int = 3,
    /**
     * 모든 재시도가 실패했을 때 호출된다. 호출자가 "DB에 기록했다"고 낙관적으로 갱신해 둔
     * 메모리 캐시를 되돌리는 용도(레거시 `ClsQuartzJobNetCheck`의 `onFailed` 콜백 대응) —
     * 되돌리지 않으면 다음 사이클에 "변경 없음"으로 오판해 재시도 기회를 영영 잃는다.
     */
    val onFailed: (() -> Unit)? = null,
    val execute: suspend () -> Unit,
)

/**
 * 디바이스 IP로 파티셔닝된 비동기 DB 쓰기 큐(계획서 3.5/3.7절).
 *
 * 레거시 `DatabaseWriterService`(8-shard 큐, 샤드별 워커 1개)의 Kotlin 이식이다.
 * `partitionKey.hashCode() % shardCount`로 샤드를 고정해 **같은 디바이스의 쓰기는 항상 같은
 * 워커가 순서대로 처리**하고, 서로 다른 디바이스 간에는 순서를 강제하지 않아 병렬성을 확보한다.
 * 실패한 작업은 큐 뒤로 다시 넣지 않고(순서 보장을 위해) 그 자리에서 지수 백오프 없이 재시도한다.
 */
class GateDbWriteQueue(
    private val shardCount: Int,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val logger = LoggerFactory.getLogger(GateDbWriteQueue::class.java)

    private val shards: List<Channel<GateDbWriteTask>> = List(shardCount) { Channel(capacity = 1000) }
    private val droppedCount = AtomicLong(0)

    private val workerJob: Job = scope.launch {
        shards.forEachIndexed { index, shard ->
            launch { runShardWorker(index, shard) }
        }
    }

    /**
     * 작업을 파티션 큐에 넣는다. 큐가 가득 차면 드롭하고 카운터만 올린다(계획서 3.5절 방어적 설계).
     *
     * 드롭도 "최종 실패"의 일종이므로 [GateDbWriteTask.onFailed]를 반드시 호출해야 한다 — 그렇지
     * 않으면 호출자가 낙관적으로 갱신해 둔 캐시([GateConnectionState.markNetStateIfChanged])가
     * 되돌아가지 않아, 다음 동일 상태 패킷이 "변경 없음"으로 오판되고 해당 레인은 큐가 여유를
     * 되찾을 때까지 — 최악의 경우 반대 상태로 전이될 때까지 — DB에 영영 반영되지 않는다.
     */
    fun enqueue(task: GateDbWriteTask) {
        val shardIndex = shardIndexOf(task.partitionKey)
        val result = shards[shardIndex].trySendBlocking(task)
        if (result.isFailure) {
            droppedCount.incrementAndGet()
            logger.error("DB 쓰기 큐가 가득 차 작업을 드롭했습니다: shard={}, op={}", shardIndex, task.operationName)
            try {
                task.onFailed?.invoke()
            } catch (ex: Exception) {
                logger.error("DB 쓰기 드롭 콜백 오류: op={}", task.operationName, ex)
            }
        }
    }

    fun droppedCount(): Long = droppedCount.get()

    fun shutdown() {
        shards.forEach { it.close() }
        workerJob.cancel()
    }

    private suspend fun runShardWorker(shardIndex: Int, shard: Channel<GateDbWriteTask>) {
        for (task in shard) {
            var attempt = 0
            var succeeded = false
            while (!succeeded && attempt < task.maxAttempts) {
                attempt++
                try {
                    task.execute()
                    succeeded = true
                } catch (ex: Exception) {
                    logger.warn(
                        "DB 쓰기 실패(shard={}, op={}, attempt={}/{})",
                        shardIndex, task.operationName, attempt, task.maxAttempts, ex,
                    )
                }
            }
            if (!succeeded) {
                logger.error("DB 쓰기 최종 실패: shard={}, op={}", shardIndex, task.operationName)
                try {
                    task.onFailed?.invoke()
                } catch (ex: Exception) {
                    // 콜백 예외로 샤드 워커가 죽으면 해당 파티션의 모든 후속 쓰기가 멈춘다.
                    logger.error("DB 쓰기 실패 콜백 오류: op={}", task.operationName, ex)
                }
            }
        }
    }

    private fun shardIndexOf(partitionKey: String): Int =
        (partitionKey.hashCode() and Int.MAX_VALUE) % shardCount
}
