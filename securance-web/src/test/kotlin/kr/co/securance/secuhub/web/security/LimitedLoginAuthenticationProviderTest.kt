package kr.co.securance.secuhub.web.security

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.DisabledException
import org.springframework.security.authentication.LockedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsPasswordService
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.authentication.WebAuthenticationDetails
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class LimitedLoginAuthenticationProviderTest {

    private val checks = AtomicInteger()

    /** 모두 동시에 검사 단계에 머물도록 붙잡아 둘 때 쓴다. */
    private var gate: CountDownLatch? = null

    private val encoder = object : PasswordEncoder {
        override fun encode(rawPassword: CharSequence?): String = "enc:$rawPassword"
        override fun matches(rawPassword: CharSequence?, encodedPassword: String?): Boolean {
            if (encodedPassword != "enc:userNotFoundPassword") checks.incrementAndGet()
            gate?.await(5, TimeUnit.SECONDS)
            return encodedPassword == "enc:$rawPassword"
        }
    }

    private val users = UserDetailsService { name ->
        when (name) {
            "alice" -> User.withUsername(name).password("enc:right").authorities("ROLE_VIEW").build()
            "off" -> User.withUsername(name).password("enc:right").authorities("ROLE_VIEW").disabled(true).build()
            else -> throw UsernameNotFoundException(name)
        }
    }

    private fun provider(ipLimit: Int = 30) = LimitedLoginAuthenticationProvider(
        users, encoder,
        object : UserDetailsPasswordService {
            override fun updatePassword(user: UserDetails, newPassword: String?): UserDetails = user
        },
        LoginAttemptService(settings = SecuritySettingsProperties(loginIpMaxFailures = ipLimit)),
    )

    private fun token(name: String, password: String, ip: String = "10.0.0.1") =
        UsernamePasswordAuthenticationToken.unauthenticated(name, password).apply {
            details = WebAuthenticationDetails(MockHttpServletRequest().apply { remoteAddr = ip })
        }

    @Test
    fun `동시에 보낸 로그인도 비밀번호를 다섯 번까지만 검사한다`() {
        val provider = provider()
        gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(20)
        try {
            val results = List(20) { pool.submit<Throwable?> { runCatching { provider.authenticate(token("alice", "wrong")) }.exceptionOrNull() } }
            // 한도를 넘은 15건은 검사 없이 바로 거부되어 먼저 끝난다.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (results.count { it.isDone } < 15 && System.nanoTime() < deadline) Thread.sleep(5)
            gate!!.countDown()

            val errors = results.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(5, errors.count { it is BadCredentialsException })
            assertEquals(15, errors.count { it is LockedException })
            assertEquals(5, checks.get())
        } finally {
            gate!!.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `잠긴 뒤에는 맞는 비밀번호도 거부한다`() {
        val provider = provider()
        repeat(5) { assertFailsWith<BadCredentialsException> { provider.authenticate(token("alice", "wrong")) } }

        assertFailsWith<LockedException> { provider.authenticate(token("alice", "right")) }
    }

    @Test
    fun `여러 계정을 바꿔 가며 실패해도 IP 한도에서 막힌다`() {
        val provider = provider(ipLimit = 3)
        repeat(3) { i -> assertFailsWith<BadCredentialsException> { provider.authenticate(token("ghost$i", "x")) } }

        assertFailsWith<LockedException> { provider.authenticate(token("alice", "right")) }
        assertNotNull(provider.authenticate(token("alice", "right", ip = "10.0.0.2")))
    }

    @Test
    fun `사용 중지된 계정의 시도는 실패로 세지 않는다`() {
        val provider = provider()

        repeat(10) { assertFailsWith<DisabledException> { provider.authenticate(token("off", "right")) } }
    }
}
