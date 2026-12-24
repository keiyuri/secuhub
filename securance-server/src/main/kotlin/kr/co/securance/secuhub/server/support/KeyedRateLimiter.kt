package kr.co.securance.secuhub.server.support

import java.time.Duration

/**
 * 키(게이트 IP)마다 [window] 동안 [limit]번까지만 허용한다. 고장 난 장비나 반복 접속이 로그와 DB 쓰기를
 * 독차지하지 않게 하는 용도다. 키는 [maxKeys]개까지만 기억하고 오래 쓰지 않은 것부터 잊는다.
 */
class KeyedRateLimiter(
    private val limit: Int,
    window: Duration,
    private val maxKeys: Int = 1_000,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /**
     * @property allowed 이번 건을 처리해도 되는지.
     * @property limitReached 이 구간에서 처음 거부된 건인지(안내를 한 번만 남길 때 쓴다).
     * @property suppressedBefore 직전 구간에서 거부한 건수. 새 구간의 첫 건에만 0보다 클 수 있다.
     */
    data class Decision(val allowed: Boolean, val limitReached: Boolean, val suppressedBefore: Int)

    private class Usage(val startedAt: Long, var count: Int = 0)

    private val windowNanos = window.toNanos()
    private val usages = object : LinkedHashMap<String, Usage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Usage>?): Boolean = size > maxKeys
    }

    @Synchronized
    fun check(key: String): Decision {
        val now = nanoTime()
        val previous = usages[key]
        val expired = previous != null && now - previous.startedAt >= windowNanos
        val usage = if (previous == null || expired) Usage(now).also { usages[key] = it } else previous
        usage.count++
        return Decision(
            allowed = usage.count <= limit,
            limitReached = usage.count == limit + 1,
            suppressedBefore = if (expired) (previous.count - limit).coerceAtLeast(0) else 0,
        )
    }
}
