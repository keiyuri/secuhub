package kr.co.securance.secuhub.web.security

import kr.co.securance.secuhub.domain.entity.AppUser
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.core.context.SecurityContextHolder
import java.util.Optional

class AccessScopeTest {
    private val users = mock(AppUserRepository::class.java)
    private val provider = AccessScopeProvider(users, mock(GateDetailRepository::class.java))

    @AfterEach
    fun clear() = SecurityContextHolder.clearContext()

    @Test
    fun `그룹이 제한된 사용자는 위치 자체를 바꿀 수 없다`() {
        // 위치 수정·삭제는 그 위치의 모든 그룹에 영향을 준다.
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("u", "")
        `when`(users.findById("u")).thenReturn(
            Optional.of(AppUser(userId = "u", passwordHash = "h", userName = "n", authLoc = "ALL", authGrp = "3")),
        )

        assertThrows<AccessDeniedException> { provider.requireLocation(1) }
    }

    @Test
    fun `계정이 사라진 세션은 아무것도 허용하지 않는다`() {
        `when`(users.findById("gone")).thenReturn(Optional.empty())

        assertFalse(provider.scopeOf("gone").allows(1, 1))
    }

    @Test
    fun `로그인을 끈 화면의 익명 요청은 범위 제한이 없다`() {
        SecurityContextHolder.getContext().authentication =
            AnonymousAuthenticationToken("key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))

        assertFalse(provider.current().restricted)
    }

    @Test
    fun `ALL과 빈 값은 제한이 없다`() {
        assertFalse(AccessScope.of("ALL", "").restricted)
        assertFalse(AccessScope.of(" all ", null).restricted)
    }

    @Test
    fun `위치와 그룹 축을 각각 적용한다`() {
        val scope = AccessScope.of("1,2", "10")
        assertTrue(scope.allows(2, 10))
        assertFalse(scope.allows(3, 10))
        assertFalse(scope.allows(1, 11))
    }

    @Test
    fun `해석할 수 없는 값만 있으면 아무것도 허용하지 않는다`() {
        assertFalse(AccessScope.of("abc", "ALL").allows(1, 1))
    }

    @Test
    fun `제한된 범위는 더 넓은 계정을 포함하지 않는다`() {
        val mine = AccessScope.of("1,2", "ALL")
        assertTrue(mine.covers(AccessScope.of("1", "ALL")))
        assertFalse(mine.covers(AccessScope.of("ALL", "ALL")))
        assertFalse(mine.covers(AccessScope.of("1,3", "ALL")))
    }
}
