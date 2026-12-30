package kr.co.securance.secuhub.web.security

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.text.Normalizer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale

/**
 * 로그인 브루트포스 방어. 계정마다 [MAX_ATTEMPTS]번 실패하면 [LOCK_DURATION] 동안 잠그고, 한 IP의 실패도
 * 따로 세어 여러 계정에 같은 비밀번호를 넣어 보는 공격을 막는다.
 *
 * **비밀번호를 검사하기 전에 자리를 예약한다.** 검사가 끝난 뒤에 실패를 세면, 동시에 보낸 요청이 모두
 * 잠금 확인을 통과해 한도보다 많이 시도할 수 있다. [LimitedLoginAuthenticationProvider]가 [tryAcquire]로
 * 예약하고 결과에 따라 [succeed]/[fail]/[release] 중 하나로 정산한다.
 *
 * **추적 상한([MAX_TRACKED_KEYS])에 닿으면 잠기지 않은 항목부터 오래된 순으로 버린다.** 새 아이디를 무시하면
 * 가짜 아이디로 표를 채워 방어를 끌 수 있고, 잠긴 항목까지 버리면 가짜 아이디로 잠금을 풀 수 있다.
 *
 * 다중 인스턴스 배포에서는 인스턴스마다 따로 센다. Redis 캐시를 켜면 공유 스토어로 옮기는 것이 후속 과제다.
 */
@Component
class LoginAttemptService(
    private val clock: Clock = Clock.systemDefaultZone(),
    private val settings: SecuritySettingsProperties = SecuritySettingsProperties(),
) {
    private val logger = LoggerFactory.getLogger(LoginAttemptService::class.java)

    private class Attempt {
        var failures = 0
        var pending = 0
        var lockedUntil: Instant? = null

        /** IP 집계에만 쓴다. 이 시각부터 [LOCK_DURATION]이 지나면 실패 수를 다시 센다. */
        var windowStart: Instant? = null
    }

    /** [tryAcquire] 한 번의 예약. 정확히 한 번 정산해야 한다. */
    class Ticket internal constructor(internal val username: String, internal val account: Any, internal val ip: Any?)

    // accessOrder=true라 get도 순서를 바꾸는 쓰기 연산이다. 모든 접근을 lock으로 묶는다.
    private val lock = Any()
    private val accounts = LinkedHashMap<String, Attempt>(16, 0.75f, true)
    private val ips = LinkedHashMap<String, Attempt>(16, 0.75f, true)

    // DB의 user_id 비교(utf8mb4_general_ci)는 대소문자·악센트·뒤 공백을 구분하지 않는다 — 키를 통일하지
    // 않으면 "Admin"이나 "àdmin"처럼 바꿔 입력해 잠금 횟수를 늘릴 수 있다. 있는 계정은 호출부가 DB의 아이디로 바꿔
    // 넘기므로(LimitedLoginAuthenticationProvider) 이 정규화는 없는 아이디의 키를 모으는 역할이다.
    // 길이를 자르는 것은 수 MB짜리 아이디를 여러 개 보내 메모리를 채우지 못하게 하기 위해서다.
    private fun keyOf(username: String): String =
        Normalizer.normalize(username.take(MAX_KEY_LENGTH).trimEnd(), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)

    fun isLocked(username: String): Boolean = synchronized(lock) {
        accounts[keyOf(username)]?.let { isLocked(it, Instant.now(clock)) } ?: false
    }

    /** @return 비밀번호를 검사해도 되면 예약, 계정이 잠겼거나 IP 한도에 닿았으면 null. */
    fun tryAcquire(username: String, ip: String?): Ticket? = synchronized(lock) {
        val now = Instant.now(clock)
        val ipAttempt = if (ip == null || settings.loginIpMaxFailures <= 0) null else trackedIp(ip, now)
        if (ipAttempt != null && ipAttempt.failures + ipAttempt.pending >= settings.loginIpMaxFailures) return null

        val key = keyOf(username)
        val known = accounts[key]
        if (known != null && isLocked(known, now)) return null
        // 잠금 시간이 지났으면 새로 센다.
        val account = known?.takeIf { it.lockedUntil == null } ?: Attempt().also { put(accounts, key, it, now) }
        if (account.failures + account.pending >= MAX_ATTEMPTS) return null

        account.pending++
        ipAttempt?.let { it.pending++ }
        Ticket(username, account, ipAttempt)
    }

    /** 비밀번호가 틀렸다. */
    fun fail(ticket: Ticket): Unit = synchronized(lock) {
        settle(ticket)
        val account = ticket.account as Attempt
        account.failures++
        if (account.failures >= MAX_ATTEMPTS && account.lockedUntil == null) {
            account.lockedUntil = Instant.now(clock).plus(LOCK_DURATION)
            logger.warn("로그인 실패가 {}번 쌓여 계정을 {}분 동안 잠급니다: {}", MAX_ATTEMPTS, LOCK_DURATION.toMinutes(), oneLine(ticket.username))
        }
        val ip = ticket.ip as Attempt? ?: return
        ip.failures++
        if (ip.failures == settings.loginIpMaxFailures) {
            logger.warn("한 IP의 로그인 실패가 {}번 쌓여 이 IP의 로그인을 잠시 막습니다. 마지막 계정: {}", ip.failures, oneLine(ticket.username))
        }
    }

    /** 로그인했다. 이 계정의 실패 기록은 지우지만, 이미 걸린 잠금과 IP 기록은 남긴다. */
    fun succeed(ticket: Ticket): Unit = synchronized(lock) {
        settle(ticket)
        val account = ticket.account as Attempt
        if (account.lockedUntil == null) account.failures = 0
    }

    /** 비밀번호와 무관한 이유(사용 중지 계정, DB 장애)로 끝났다. 실패로 세지 않는다. */
    fun release(ticket: Ticket): Unit = synchronized(lock) { settle(ticket) }

    private fun settle(ticket: Ticket) {
        (ticket.account as Attempt).pending--
        (ticket.ip as Attempt?)?.let { it.pending-- }
    }

    private fun trackedIp(ip: String, now: Instant): Attempt {
        val attempt = ips[ip] ?: Attempt().also { put(ips, ip, it, now) }
        val start = attempt.windowStart
        if (start == null || !now.isBefore(start.plus(LOCK_DURATION))) {
            attempt.windowStart = now
            attempt.failures = 0
        }
        return attempt
    }

    private fun isLocked(attempt: Attempt, now: Instant): Boolean = attempt.lockedUntil?.let(now::isBefore) ?: false

    private fun put(target: LinkedHashMap<String, Attempt>, key: String, attempt: Attempt, now: Instant) {
        if (target.size >= MAX_TRACKED_KEYS && key !in target) {
            val victim = target.entries.firstOrNull { (_, it) ->
                it.pending == 0 && !isLocked(it, now) &&
                    (settings.loginIpMaxFailures <= 0 || it.windowStart == null || it.failures < settings.loginIpMaxFailures)
            } ?: target.entries.first()
            target.remove(victim.key)
        }
        target[key] = attempt
    }

    // 아이디에 줄바꿈을 넣어 가짜 기록을 끼워 넣는 것을 막는다.
    private fun oneLine(value: String): String = value.replace(CONTROL_CHARS, "_").take(MAX_LOGGED_NAME)

    companion object {
        private val COMBINING_MARKS = Regex("\\p{M}+")
        private val CONTROL_CHARS = Regex("\\p{Cntrl}")
        private const val MAX_LOGGED_NAME = 50
        private const val MAX_KEY_LENGTH = 200
        const val MAX_ATTEMPTS = 5
        const val MAX_TRACKED_KEYS = 10_000
        val LOCK_DURATION: Duration = Duration.ofMinutes(15)
    }
}
