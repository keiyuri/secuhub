package kr.co.securance.secuhub

import kr.co.securance.secuhub.domain.entity.AppUser
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import kr.co.securance.secuhub.web.security.LimitedLoginAuthenticationProvider
import org.junit.jupiter.api.Test
import org.springframework.aop.support.AopUtils
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.authentication.ProviderManager
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 애플리케이션 컨텍스트 로드 스모크 테스트(Opus 리뷰 지적 — `securance-app`은 실제 조립 모듈인데도
 * 스프링 컨텍스트가 뜨는지 확인하는 테스트가 하나도 없었다).
 *
 * common → protocol → domain → server → scheduler → web 6개 모듈의 빈이 한 컨텍스트에 모두 올라올 때
 * 발생하는 조립 오류(빈 충돌, `@ConfigurationProperties` 바인딩 실패, 순환 참조 등)는 지금까지 실제
 * 기동 시에만 드러났다. 이 테스트는 그 실패를 CI에서 잡기 위한 최소 안전망이다.
 *
 * 운영 DB(MariaDB)는 이 테스트의 목적(빈 조립 검증)에 필수가 아니고, 운영 스키마가 MariaDB 전용
 * 문법(VIRTUAL 컬럼 등)을 써서 H2로 그대로 재현하기도 어렵다. 대신 Hibernate `ddl-auto=create-drop`으로 엔티티 매핑에서 직접 스키마를 생성한다 —
 * "운영 스키마와 100% 동일한 DB 위에서 동작하는가"가 아니라 "빈 그래프가 정상 조립되는가"만 검증한다.
 */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:securance-app-context-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "securance.db-check.enabled=false", // H2에는 MariaDB information_schema/시퀀스가 없다
        // 실제 게이트 포트(28010)를 점유하지 않도록 임의 포트를 쓴다(GateTcpServer.boundPort 참고).
        "securance.server.port=0",
        "securance.security.login-ip-max-failures=7",
        "securance.clients.file=build/test-clients/app.ctlg",
    ],
)
class SecuranceApplicationTests {

    @Autowired
    private lateinit var authenticationConfiguration: AuthenticationConfiguration

    @Autowired
    private lateinit var webApplicationContext: WebApplicationContext

    @Autowired
    private lateinit var users: AppUserRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Test
    fun `실제 로그인 요청에 계정 잠금과 설정한 IP 한도를 적용한다`() {
        listOf("alice", "bob").forEach {
            users.save(AppUser(userId = it, passwordHash = passwordEncoder.encode("right-password")!!, userName = it))
        }
        val mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
            .apply<DefaultMockMvcBuilder>(springSecurity()).build()
        fun login(user: String, password: String, ip: String): Boolean = mockMvc.perform(
            post("/login").with(csrf()).with { it.apply { remoteAddr = ip } }
                .param("username", user).param("password", password),
        ).andReturn().request.getSession(false)?.getAttribute("SPRING_SECURITY_CONTEXT") != null

        assertTrue(login("alice", "right-password", "10.0.0.1"))
        repeat(5) { assertFalse(login("alice", "wrong", "10.0.0.1")) }
        assertFalse(login("alice", "right-password", "10.0.0.2"), "계정 잠금은 다른 IP에도 적용돼야 한다")

        assertTrue(login("bob", "right-password", "10.0.0.1"), "IP 한도(7) 전에는 다른 계정을 막지 않는다")
        repeat(2) { assertFalse(login("ghost$it", "wrong", "10.0.0.1")) }
        assertFalse(login("bob", "right-password", "10.0.0.1"), "설정한 IP 한도가 적용돼야 한다")
        assertTrue(login("bob", "right-password", "10.0.0.2"))
    }

    @Test
    fun `비밀번호 로그인은 시도 횟수를 제한하는 provider만 거친다`() {
        // 기본 DaoAuthenticationProvider가 함께 등록되면 제한에 걸린 요청이 그쪽으로 통과한다.
        val manager = authenticationConfiguration.authenticationManager as ProviderManager

        assertEquals(listOf(LimitedLoginAuthenticationProvider::class.java), manager.providers.map { AopUtils.getTargetClass(it) })
    }

    @Test
    fun `애플리케이션 컨텍스트가 정상적으로 로드된다`() {
        // 컨텍스트 로드 자체가 검증 대상이므로 본문은 비워둔다 — 로드 실패 시 이 테스트가 예외로 실패한다.
    }
}
