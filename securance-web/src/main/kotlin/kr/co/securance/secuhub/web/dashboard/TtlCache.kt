package kr.co.securance.secuhub.web.dashboard

import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 여러 사용자가 같은 값을 보게 하는 짧은 공유 캐시. 접속자 수와 관계없이 [ttl]마다 한 번만 읽는다.
 *
 * 읽기에 실패하면 null을 돌려주고 그 결과도 [ttl] 동안 유지한다 — DB가 응답하지 않을 때 접속자마다
 * 다시 기다리지 않게 하기 위해서다. 이전 값을 돌려주지는 않는다(낡은 값이 현재 값으로 보인다).
 */
internal class TtlCache<T : Any>(
    private val name: String,
    private val ttl: Duration,
    private val clock: Clock,
    private val load: () -> T,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private var loadedAt: Instant? = null
    private var value: T? = null

    @Synchronized
    fun get(): T? {
        // 시계가 뒤로 가면 경과 시간이 음수가 된다. 그때도 만료로 본다.
        val elapsed = loadedAt?.let { Duration.between(it, clock.instant()) }
        if (elapsed == null || elapsed.isNegative || elapsed >= ttl) {
            value = runCatching(load).onFailure { log.warn("대시보드 {} 조회 실패", name, it) }.getOrNull()
            loadedAt = clock.instant()
        }
        return value
    }
}
