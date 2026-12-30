package kr.co.securance.secuhub.web.admin

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kr.co.securance.secuhub.web.security.AccessScope
import kr.co.securance.secuhub.web.security.scopeProviderOf
import kr.co.securance.secuhub.domain.entity.AppUser
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import org.springframework.security.core.session.SessionRegistryImpl
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.slf4j.LoggerFactory
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [UserManagementService] 검증 — 전체 프로젝트 재감사(2026-08-10)에서 지적된 항목 중
 * "물리 제어/계정 관리 경로에 테스트가 전혀 없다"는 문제를 해소하기 위한 최소 커버리지.
 * 특히 [UserManagementService.delete]의 "로그인 중인 계정 삭제 금지" 가드는 실수로 깨지면
 * 관리자가 스스로를 잠글 수 있는 항목이라 우선 검증한다.
 */
class UserManagementServiceTest {

    private fun user(
        userId: String = "tester",
        passwordHash: String = "hashed",
        userName: String = "테스터",
        useYn: Boolean = true,
        authView: Boolean = true,
        authControl: Boolean = false,
        authAdmin: Boolean = false,
    ) = AppUser(
        userId = userId,
        passwordHash = passwordHash,
        userName = userName,
        useYn = useYn,
        authView = authView,
        authControl = authControl,
        authAdmin = authAdmin,
    )

    @Test
    fun `대소문자를 바꿔도 로그인 중인 계정은 삭제할 수 없다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val service = UserManagementService(userRepository, mock(PasswordEncoder::class.java), scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        assertThrows<IllegalArgumentException> { service.delete(userId = "ADMIN", currentUserId = "admin") }

        verify(userRepository, never()).deleteById(org.mockito.ArgumentMatchers.anyString())
    }

    @Test
    fun `현재 로그인 중인 계정과 동일한 userId는 삭제를 거부한다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        val ex = assertThrows<IllegalArgumentException> {
            service.delete(userId = "admin", currentUserId = "admin")
        }

        assertEquals("로그인 중인 계정은 삭제할 수 없습니다.", ex.message)
        verify(userRepository, never()).deleteById(org.mockito.ArgumentMatchers.anyString())
    }

    @Test
    fun `다른 계정으로 로그인 중이면 삭제를 허용한다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        service.delete(userId = "target", currentUserId = "admin")

        verify(userRepository).deleteById("target")
    }

    @Test
    fun `currentUserId가 null(비인증 컨텍스트)이어도 삭제를 허용한다`() {
        // SecurityContextHolder.getContext().authentication이 없는 경로(배치/테스트 등) 방어.
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        service.delete(userId = "target", currentUserId = null)

        verify(userRepository).deleteById("target")
    }

    @Test
    fun `이미 존재하는 아이디로 생성 시도하면 거부한다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        `when`(userRepository.existsById("dup")).thenReturn(true)

        val ex = assertThrows<IllegalArgumentException> {
            service.create(UserForm(userId = "dup", password = "pw", userName = "중복"))
        }

        assertEquals("이미 존재하는 아이디입니다: dup", ex.message)
        verify(userRepository, never()).save(org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `생성 시 비밀번호는 평문이 아니라 인코딩된 값으로 저장된다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        `when`(userRepository.existsById("newbie")).thenReturn(false)
        `when`(passwordEncoder.encode("plain-pw")).thenReturn("encoded-pw")

        service.create(UserForm(userId = "newbie", password = "plain-pw", userName = "신규"))

        val captor = ArgumentCaptor.forClass(AppUser::class.java)
        verify(userRepository).save(captor.capture())
        assertEquals("encoded-pw", captor.value.passwordHash)
        assertFalse(captor.value.passwordHash == "plain-pw")
    }

    @Test
    fun `수정 시 비밀번호를 비워두면 기존 해시가 유지된다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        val existing = user(userId = "keep", passwordHash = "original-hash")
        `when`(userRepository.findById("keep")).thenReturn(Optional.of(existing))

        service.update("keep", UserForm(userId = "keep", password = "", userName = "이름변경"))

        assertEquals("original-hash", existing.passwordHash)
        assertEquals("이름변경", existing.userName)
        verify(passwordEncoder, never()).encode(org.mockito.ArgumentMatchers.anyString())
    }

    @Test
    fun `수정 시 비밀번호를 입력하면 새로 인코딩되어 갱신된다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        val existing = user(userId = "keep", passwordHash = "original-hash")
        `when`(userRepository.findById("keep")).thenReturn(Optional.of(existing))
        `when`(passwordEncoder.encode("new-pw")).thenReturn("new-hash")

        service.update("keep", UserForm(userId = "keep", password = "new-pw", userName = "이름변경"))

        assertEquals("new-hash", existing.passwordHash)
    }

    @Test
    fun `존재하지 않는 userId 수정 시도는 예외를 던진다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        `when`(userRepository.findById("ghost")).thenReturn(Optional.empty())

        assertThrows<NoSuchElementException> {
            service.update("ghost", UserForm(userId = "ghost", password = "", userName = "유령"))
        }
    }

    @Test
    fun `아직 BCrypt로 승격되지 않은(레거시 평문) 계정만 개수에 포함한다`() {
        // upgradeEncoding은 LegacyAwarePasswordEncoder가 "평문이라 다음 로그인 시 재해시가
        // 필요하다"고 알릴 때 true를 반환한다(2026-09-03 코드 리뷰 지적: 휴면 계정은 평문으로
        // 무기한 남을 수 있어 관리 화면에 개수를 노출한다).
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        val legacy = user(userId = "legacy", passwordHash = "plain-text")
        val upgraded = user(userId = "upgraded", passwordHash = "\$2a\$10\$hashed")
        `when`(userRepository.findAll()).thenReturn(listOf(legacy, upgraded))
        `when`(passwordEncoder.upgradeEncoding("plain-text")).thenReturn(true)
        `when`(passwordEncoder.upgradeEncoding("\$2a\$10\$hashed")).thenReturn(false)

        assertEquals(1L, service.legacyPlaintextCount())
    }

    @Test
    fun `선택한 위치·그룹을 저장하고 고르지 않으면 ALL로 저장한다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val target = user(userId = "target")
        `when`(userRepository.findById("target")).thenReturn(Optional.of(target))
        val service = UserManagementService(userRepository, mock(PasswordEncoder::class.java), scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        service.update("target", UserForm(userId = "target", userName = "a", authLocIds = listOf(10L, 1L)), "admin")

        assertEquals("1,10", target.authLoc)
        assertEquals("ALL", target.authGrp)
    }

    @Test
    fun `로그인 중인 계정의 권한 범위는 바꾸지 않는다`() {
        val userRepository = mock(AppUserRepository::class.java)
        `when`(userRepository.findById("admin")).thenReturn(Optional.of(user(userId = "admin")))
        val service = UserManagementService(userRepository, mock(PasswordEncoder::class.java), scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
        val form = UserForm(userId = "admin", userName = "a", authAdmin = true, authLocIds = listOf(1L))

        assertThrows<IllegalArgumentException> { service.update("admin", form, "admin") }
    }

    @Test
    fun `계정을 비활성화하면 그 사용자의 기존 세션을 만료시킨다`() {
        val userRepository = mock(AppUserRepository::class.java)
        `when`(userRepository.findById("target")).thenReturn(Optional.of(user(userId = "target")))
        val registry = SessionRegistryImpl()
        val principal = org.springframework.security.core.userdetails.User("target", "x", emptyList())
        registry.registerNewSession("s1", principal)
        val service = UserManagementService(userRepository, mock(PasswordEncoder::class.java), scopeProviderOf(), registry, scopeOptions())

        service.update("target", UserForm(userId = "target", userName = "a", useYn = false), "admin")

        kotlin.test.assertTrue(registry.getSessionInformation("s1")!!.isExpired)
    }

    /** 본인 계정을 [form]대로 고친 뒤 본인 세션이 만료됐는지. */
    private fun selfSessionExpired(form: UserForm): Boolean {
        val userRepository = mock(AppUserRepository::class.java)
        `when`(userRepository.findById("admin"))
            .thenReturn(Optional.of(user(userId = "admin", authControl = true, authAdmin = true)))
        val encoder = mock(PasswordEncoder::class.java)
        `when`(encoder.encode("secret123")).thenReturn("new-hash")
        val registry = SessionRegistryImpl()
        registry.registerNewSession("s1", org.springframework.security.core.userdetails.User("admin", "x", emptyList()))
        val service = UserManagementService(userRepository, encoder, scopeProviderOf(), registry, scopeOptions())

        service.update("admin", form, "admin")

        return registry.getSessionInformation("s1")!!.isExpired
    }

    @Test
    fun `본인의 권한을 해제하면 본인 세션도 만료시킨다`() {
        assertTrue(selfSessionExpired(UserForm(userId = "admin", userName = "a", authAdmin = true)))
    }

    @Test
    fun `본인의 이름이나 비밀번호만 바꾸면 세션을 유지한다`() {
        val form = UserForm(userId = "admin", userName = "새 이름", password = "secret123", authControl = true, authAdmin = true)

        assertFalse(selfSessionExpired(form))
    }

    private fun scopeOptions(groupIds: List<Long> = emptyList()): ScopeOptionProvider =
        mock(ScopeOptionProvider::class.java).also {
            `when`(it.options()).thenReturn(ScopeOptions(emptyList(), groupIds.map { id -> ScopeOption(id, "g$id") }))
        }

    private fun updateWithoutSelection(existingGroups: List<Long>): String {
        val userRepository = mock(AppUserRepository::class.java)
        val target = user().apply { authGrp = "5" }
        `when`(userRepository.findById("tester")).thenReturn(Optional.of(target))
        val service = UserManagementService(
            userRepository, mock(PasswordEncoder::class.java), scopeProviderOf(), SessionRegistryImpl(), scopeOptions(existingGroups),
        )

        service.update("tester", UserForm(userId = "tester", userName = "새 이름"), currentUserId = "admin")

        return target.authGrp.orEmpty()
    }

    @Test
    fun `삭제된 그룹만 가진 계정은 선택 없이 저장해도 전체 권한이 되지 않는다`() {
        assertEquals("5", updateWithoutSelection(existingGroups = emptyList()))
    }

    @Test
    fun `존재하는 그룹을 모두 해제하면 전체 권한이 된다`() {
        assertEquals("ALL", updateWithoutSelection(existingGroups = listOf(5L)))
    }

    @Test
    fun `범위가 제한된 관리자는 자기 범위 안의 계정만 볼 수 있다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val inside = user(userId = "inside").apply { authLoc = "1" }
        val outside = user(userId = "outside").apply { authLoc = "2" }
        val all = user(userId = "all")
        `when`(userRepository.findByUseYnTrueOrderByUserId()).thenReturn(listOf(all, inside, outside))
        `when`(userRepository.findById("outside")).thenReturn(Optional.of(outside))
        val scope = scopeProviderOf(AccessScope(setOf(1L), null))
        val service = UserManagementService(userRepository, mock(PasswordEncoder::class.java), scope, SessionRegistryImpl(), scopeOptions())

        assertEquals(listOf("inside"), service.findAll().map { it.userId })
        assertEquals(null, service.findByIdOrNull("outside"))
    }

    /** [block]이 남긴 사용자 변경 기록. */
    private fun auditOf(block: () -> Unit): List<String> {
        val logger = LoggerFactory.getLogger(UserManagementService::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.detachAppender(appender)
        }
        return appender.list.map { it.formattedMessage }.filter { it.startsWith("[사용자변경]") }
    }

    private fun auditService(repository: AppUserRepository): UserManagementService {
        val encoder = mock(PasswordEncoder::class.java)
        `when`(encoder.encode("secret123")).thenReturn("new-hash")
        return UserManagementService(repository, encoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())
    }

    @Test
    fun `등록하면 작업자와 대상과 권한을 기록하고 비밀번호는 남기지 않는다`() {
        val service = auditService(mock(AppUserRepository::class.java))
        val form = UserForm(userId = "new-user", userName = "새 사용자", password = "secret123", authAdmin = true)

        val line = auditOf { service.create(form, currentUserId = "admin") }.single()

        assertTrue(line.contains("작업자=admin"), line)
        assertTrue(line.contains("관리=Y"), line)
        assertTrue(line.contains("대상=new-user"), line)
        assertFalse(line.contains("secret123") || line.contains("new-hash"), line)
    }

    @Test
    fun `수정하면 바꾸기 전과 후의 권한을 기록한다`() {
        val repository = mock(AppUserRepository::class.java)
        `when`(repository.findById("tester")).thenReturn(Optional.of(user()))
        val form = UserForm(userId = "tester", userName = "테스터", password = "secret123", authControl = true)

        val line = auditOf { auditService(repository).update("tester", form, currentUserId = "admin") }.single()

        assertTrue(line.contains("작업자=admin") && line.contains("대상=tester"), line)
        assertTrue(line.substringBefore(" → ").contains("제어=N"), line)
        assertTrue(line.substringAfter(" → ").contains("제어=Y"), line)
        assertTrue(line.contains("비밀번호=바꿈"), line)
        assertFalse(line.contains("secret123") || line.contains("hash"), line)
    }

    @Test
    fun `삭제하면 지운 계정의 권한을 기록하고 없는 계정은 기록하지 않는다`() {
        val repository = mock(AppUserRepository::class.java)
        `when`(repository.findById("tester")).thenReturn(Optional.of(user(authAdmin = true)))
        val service = auditService(repository)

        val lines = auditOf {
            service.delete("tester", currentUserId = "admin")
            service.delete("ghost", currentUserId = "admin")
        }

        assertEquals(1, lines.size)
        assertTrue(lines[0].contains("대상=tester") && lines[0].contains("관리=Y"), lines[0])
    }

    @Test
    fun `이미 있는 계정의 아이디에 줄바꿈이 있어도 가짜 기록을 끼워 넣지 못한다`() {
        val repository = mock(AppUserRepository::class.java)
        `when`(repository.findById("old\nuser")).thenReturn(Optional.of(user(userId = "old\nuser")))

        val line = auditOf { auditService(repository).delete("old\nuser", currentUserId = "admin") }.single()

        assertTrue(line.contains("대상=old_user"), line)
    }

    @Test
    fun `트랜잭션이 커밋된 뒤에만 기록한다`() {
        val service = auditService(mock(AppUserRepository::class.java))
        TransactionSynchronizationManager.initSynchronization()
        try {
            val before = auditOf { service.create(UserForm(userId = "u", password = "secret123"), currentUserId = "admin") }
            assertTrue(before.isEmpty(), "롤백될 수 있는 변경을 먼저 기록하면 안 된다")

            val after = auditOf { TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() } }
            assertEquals(1, after.size)
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    /** 아이디가 주소 경로에 들어가므로, 방화벽이 막는 문자가 있으면 등록한 뒤 수정·삭제할 수 없다. */
    @Test
    fun `수정 주소로 쓸 수 없는 아이디는 등록을 거부한다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        `when`(passwordEncoder.encode("abcd1234")).thenReturn("encoded")
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        for (id in listOf("a/b", "a\\b", "a;b", "a%b", "a\nb", ".", "..")) {
            assertFalse(opensEditPage(id), "방화벽이 막지 않는다: $id")
            assertThrows<IllegalArgumentException>(id) {
                service.create(UserForm(userId = id, password = "abcd1234", userName = "이름"))
            }
        }
        // 로그인 필터가 아이디의 앞뒤 공백을 잘라 내므로 이런 계정은 로그인할 수 없다.
        for (id in listOf(" lead", "trail ")) {
            assertThrows<IllegalArgumentException>(id) {
                service.create(UserForm(userId = id, password = "abcd1234", userName = "이름"))
            }
        }
        verify(userRepository, never()).save(org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `한글과 기호가 든 아이디는 그대로 등록된다`() {
        val userRepository = mock(AppUserRepository::class.java)
        val passwordEncoder = mock(PasswordEncoder::class.java)
        `when`(passwordEncoder.encode("abcd1234")).thenReturn("encoded")
        val service = UserManagementService(userRepository, passwordEncoder, scopeProviderOf(), SessionRegistryImpl(), scopeOptions())

        for (id in listOf("관리자1", "kim.lee", "a-b_c@d", "a b", "a+b", "a?b", "a#b")) {
            assertTrue(opensEditPage(id), "방화벽이 막는다: $id")
            service.create(UserForm(userId = id, password = "abcd1234", userName = "이름"))
        }
    }

    private fun opensEditPage(userId: String): Boolean {
        val uri = "/admin/users/" + org.springframework.web.util.UriUtils.encodePathSegment(userId, Charsets.UTF_8) + "/edit"
        val request = org.springframework.mock.web.MockHttpServletRequest("GET", uri)
        request.servletPath = "/admin/users/$userId/edit"
        return runCatching { org.springframework.security.web.firewall.StrictHttpFirewall().getFirewalledRequest(request) }.isSuccess
    }
}
