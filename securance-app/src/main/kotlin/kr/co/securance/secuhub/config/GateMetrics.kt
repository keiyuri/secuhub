package kr.co.securance.secuhub.config

import io.micrometer.core.instrument.FunctionCounter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import kr.co.securance.secuhub.server.connection.GateConnectionRegistry
import kr.co.securance.secuhub.server.db.GateDbWriteQueue
import org.springframework.stereotype.Component

/**
 * 게이트 연결과 DB 쓰기 큐의 상태를 `/actuator/metrics`로 내보낸다.
 *
 * DB가 느려지면 큐가 찬 뒤 작업이 버려지는데, 화면과 헬스체크는 그동안에도 정상으로 보인다.
 * 외부 모니터링이 작업이 버려지기 전에(대기 건수 증가) 알 수 있게 한다.
 */
@Component
class GateMetrics(
    private val writeQueue: GateDbWriteQueue,
    private val connections: GateConnectionRegistry,
) : MeterBinder {
    override fun bindTo(registry: MeterRegistry) {
        Gauge.builder("securance.gate.connections", connections) { it.allConnections().size.toDouble() }
            .description("연결된 게이트 수").register(registry)
        Gauge.builder("securance.db.write.pending", writeQueue) { it.pendingCount().toDouble() }
            .description("DB 쓰기 큐에 쌓인 작업 수").register(registry)
        FunctionCounter.builder("securance.db.write.dropped", writeQueue) { it.droppedCount().toDouble() }
            .description("큐가 가득 차 버려진 작업 수").register(registry)
        FunctionCounter.builder("securance.db.write.failed", writeQueue) { it.finalFailureCount().toDouble() }
            .description("재시도를 모두 쓰고도 저장하지 못한 작업 수").register(registry)
        FunctionCounter.builder("securance.db.write.fallback.discarded", writeQueue) { it.fallbackDiscardedCount().toDouble() }
            .description("대체 저장이 상한까지 쌓여 버린 작업 수").register(registry)
    }
}
