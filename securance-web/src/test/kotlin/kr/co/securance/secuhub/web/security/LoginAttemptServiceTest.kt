package kr.co.securance.secuhub.web.security

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoginAttemptServiceTest {

    private fun LoginAttemptService.failOnce(username: String, ip: String? = null) = tryAcquire(username, ip)?.let(::fail)

    private fun LoginAttemptService.succeedOnce(username: String, ip: String? = null) = tryAcquire(username, ip)?.let(::succeed)

    @Test
    fun `MAX_ATTEMPTS 미만 실패는 잠기지 않는다`() {
        val service = LoginAttemptService()

        repeat(LoginAttemptService.MAX_ATTEMPTS - 1) { service.failOnce("alice") }

        assertFalse(service.isLocked("alice"))
    }

    @Test
    fun `MAX_ATTEMPTS번 실패하면 계정이 잠긴다`() {
        val service = LoginAttemptService()

        repeat(LoginAttemptService.MAX_ATTEMPTS) { service.failOnce("bob") }

        assertTrue(service.isLocked("bob"))
    }

    @Test
    fun `로그인 성공 시 실패 카운트가 초기화된다`() {
        val service = LoginAttemptService()

        repeat(LoginAttemptService.MAX_ATTEMPTS - 1) { service.failOnce("carol") }
        service.succeedOnce("carol")
        service.failOnce("carol")

        assertFalse(service.isLocked("carol"), "성공 이후 카운트가 리셋되지 않으면 1번의 추가 실패로 잠겨서는 안 된다")
    }

    @Test
    fun `악센트나 뒤 공백만 바꾼 아이디는 같은 계정으로 센다`() {
        // tb_users의 collation(utf8mb4_general_ci)은 이들을 같은 행으로 조회한다.
        val service = LoginAttemptService()
        val variants = listOf("admin", "\u00e0dmin", "ADMIN ", "adm\u00edn", "\u00e2dmin")

        variants.forEach { service.failOnce(it) }

        assertTrue(service.isLocked("admin"))
    }

    @Test
    fun `잠금 시간이 지나면 자동으로 해제된다`() {
        val fixed = Instant.parse("2026-01-01T00:00:00Z")
        val mutableClock = MutableClock(fixed)
        val service = LoginAttemptService(mutableClock)

        repeat(LoginAttemptService.MAX_ATTEMPTS) { service.failOnce("dave") }
        assertTrue(service.isLocked("dave"))

        mutableClock.instant = fixed.plus(LoginAttemptService.LOCK_DURATION).plusSeconds(1)

        assertFalse(service.isLocked("dave"))
    }

    @Test
    fun `가짜 아이디로 추적 맵을 가득 채워도 실제 계정의 실패는 계속 집계된다`() {
        // 적대적 리뷰에서 지적된 우회 시나리오 재현: 공격자가 존재하지 않는 아이디 MAX_TRACKED_KEYS개를
        // 한 번씩 실패시켜 맵을 가득 채운 뒤에도, 그 이후 등장하는 실제 계정("victim")의 실패는
        // 여전히 카운트되어 MAX_ATTEMPTS번째에 잠겨야 한다(예전에는 상한 도달 후 신규 아이디를
        // 통째로 무시해 이 시점부터 브루트포스 방어가 완전히 무력화됐다).
        val service = LoginAttemptService()

        repeat(LoginAttemptService.MAX_TRACKED_KEYS) { i -> service.failOnce("attacker-noise-$i") }

        repeat(LoginAttemptService.MAX_ATTEMPTS) { service.failOnce("victim") }

        assertTrue(service.isLocked("victim"), "맵 포화 공격 이후에도 실제 계정은 정상적으로 잠겨야 한다")
    }

    /** 잠금 해제 시각 경과를 시뮬레이션하기 위한 가변 [Clock]. */
    private class MutableClock(var instant: Instant) : Clock() {
        override fun instant(): Instant = instant
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?): Clock = this
    }

    @Test
    fun `아이디 대소문자를 바꿔도 같은 잠금이 적용된다`() {
        val service = LoginAttemptService()
        repeat(LoginAttemptService.MAX_ATTEMPTS) {
            service.failOnce("ADMIN")
        }

        assertTrue(service.isLocked("admin"))
    }

    @Test
    fun `동시에 들어온 시도도 한도까지만 비밀번호를 검사하게 한다`() {
        val service = LoginAttemptService()

        // 모두 결과가 나오기 전이라, 끝난 뒤에 세면 전부 통과한다.
        val tickets = List(50) { service.tryAcquire("alice", null) }.filterNotNull()

        assertEquals(LoginAttemptService.MAX_ATTEMPTS, tickets.size)
        tickets.forEach(service::fail)
        assertTrue(service.isLocked("alice"))
    }

    @Test
    fun `비밀번호와 무관하게 끝난 시도는 실패로 세지 않는다`() {
        val service = LoginAttemptService()

        repeat(20) { service.release(assertNotNull(service.tryAcquire("alice", "10.0.0.1"))) }

        assertNotNull(service.tryAcquire("alice", "10.0.0.1"))
    }

    @Test
    fun `가짜 아이디를 많이 넣어도 걸려 있는 잠금은 풀리지 않는다`() {
        val service = LoginAttemptService()
        repeat(LoginAttemptService.MAX_ATTEMPTS) { service.failOnce("victim") }

        repeat(LoginAttemptService.MAX_TRACKED_KEYS + 1) { i -> service.failOnce("noise-$i") }

        assertTrue(service.isLocked("victim"))
    }

    @Test
    fun `한 IP의 실패가 한도에 닿으면 다른 계정도 막고 다른 IP는 막지 않는다`() {
        val clock = MutableClock(Instant.parse("2026-01-01T00:00:00Z"))
        val service = LoginAttemptService(clock, SecuritySettingsProperties(loginIpMaxFailures = 3))
        repeat(3) { i -> service.failOnce("user$i", "10.0.0.1") }

        assertNull(service.tryAcquire("other", "10.0.0.1"))
        assertNotNull(service.tryAcquire("other", "10.0.0.2"))

        clock.instant = clock.instant.plus(LoginAttemptService.LOCK_DURATION)
        assertNotNull(service.tryAcquire("other", "10.0.0.1"))
    }

    @Test
    fun `성공해도 IP의 실패 기록은 지우지 않는다`() {
        // 자기 계정으로 한 번씩 로그인하며 다른 계정을 계속 대입하는 것을 막는다.
        val service = LoginAttemptService(settings = SecuritySettingsProperties(loginIpMaxFailures = 3))
        repeat(2) { i -> service.failOnce("user$i", "10.0.0.1") }
        service.succeedOnce("mine", "10.0.0.1")
        service.failOnce("user9", "10.0.0.1")

        assertNull(service.tryAcquire("other", "10.0.0.1"))
    }

    @Test
    fun `IP 한도를 0으로 두면 계정 잠금만 쓴다`() {
        val service = LoginAttemptService(settings = SecuritySettingsProperties(loginIpMaxFailures = 0))
        repeat(100) { i -> service.failOnce("user$i", "10.0.0.1") }

        assertNotNull(service.tryAcquire("other", "10.0.0.1"))
    }
}
