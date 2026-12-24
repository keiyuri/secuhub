package kr.co.securance.secuhub.server.tcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RegisteredGateIpsTest {

    private var now = 0L
    private val loads = AtomicInteger()
    private var registered: () -> List<String> = { listOf("10.0.0.1") }
    private val ips = RegisteredGateIps(Duration.ofSeconds(10), { now }) {
        loads.incrementAndGet()
        registered()
    }

    @Test
    fun `동시에 몰린 미등록 IP에도 한 번만 조회한다`() = runBlocking {
        val results = List(200) { i -> async(Dispatchers.Default) { ips.contains("172.16.0.$i") } }.awaitAll()

        assertTrue(results.none { it })
        assertEquals(1, loads.get())
    }

    @Test
    fun `새로 등록한 게이트는 갱신 간격이 지나면 받아들인다`() = runBlocking {
        assertFalse(ips.contains("10.0.0.2"))
        registered = { listOf("10.0.0.1", "10.0.0.2") }
        assertFalse(ips.contains("10.0.0.2"))

        now += Duration.ofSeconds(10).toNanos()

        assertTrue(ips.contains("10.0.0.2"))
    }

    @Test
    fun `조회에 실패하면 이전 목록을 쓰고 간격이 지난 뒤 다시 조회한다`() = runBlocking {
        assertTrue(ips.contains("10.0.0.1"))
        now += Duration.ofSeconds(10).toNanos()
        registered = { error("DB 장애") }

        repeat(5) { assertFalse(ips.contains("10.0.0.2")) }
        assertTrue(ips.contains("10.0.0.1"))
        assertEquals(2, loads.get())

        now += Duration.ofSeconds(10).toNanos()
        registered = { listOf("10.0.0.2") }
        assertTrue(ips.contains("10.0.0.2"))
    }

    @Test
    fun `DB가 멈춰 있는 동안에도 미등록 IP를 붙잡아 두지 않는다`() = runBlocking {
        assertTrue(ips.contains("10.0.0.1"))
        now += Duration.ofSeconds(10).toNanos()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        registered = {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            listOf("10.0.0.1")
        }
        val refreshing = async(Dispatchers.Default) { ips.contains("172.16.0.1") }
        started.await(5, TimeUnit.SECONDS)
        try {
            assertEquals(false, withTimeoutOrNull(1_000) { ips.contains("172.16.0.2") })
        } finally {
            release.countDown()
        }
        assertFalse(refreshing.await())
    }
}
