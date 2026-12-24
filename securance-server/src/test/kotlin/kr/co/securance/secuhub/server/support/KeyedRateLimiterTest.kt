package kr.co.securance.secuhub.server.support

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyedRateLimiterTest {

    private var now = 0L
    private fun limiter(limit: Int, maxKeys: Int = 10) = KeyedRateLimiter(limit, Duration.ofSeconds(60), maxKeys) { now }

    @Test
    fun `한도를 넘으면 거부하고 다음 구간의 첫 건에 거부한 건수를 알린다`() {
        val limiter = limiter(2)

        val results = List(5) { limiter.check("a") }

        assertEquals(listOf(true, true, false, false, false), results.map { it.allowed })
        assertEquals(listOf(false, false, true, false, false), results.map { it.limitReached })
        assertTrue(limiter.check("b").allowed, "키마다 따로 세야 한다")

        now += Duration.ofSeconds(60).toNanos()
        assertEquals(KeyedRateLimiter.Decision(allowed = true, limitReached = false, suppressedBefore = 3), limiter.check("a"))
        assertEquals(0, limiter.check("a").suppressedBefore)
    }

    @Test
    fun `키가 넘치면 오래 쓰지 않은 것부터 잊는다`() {
        val limiter = limiter(1, maxKeys = 2)
        limiter.check("old")
        limiter.check("recent")
        limiter.check("new")

        assertFalse(limiter.check("recent").allowed)
        assertTrue(limiter.check("old").allowed)
    }
}
