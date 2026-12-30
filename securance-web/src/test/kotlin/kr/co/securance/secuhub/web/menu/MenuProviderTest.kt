package kr.co.securance.secuhub.web.menu

import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MenuProviderTest {
    @AfterTest
    fun clearLogin() = SecurityContextHolder.clearContext()

    private fun hrefs(role: String): List<String> {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("u", "p", role)
        return MenuProvider().menu().flatMap {
            when (it) {
                is MenuNode.Item -> listOf(it.href)
                is MenuNode.Group -> it.children.map { child -> (child as MenuNode.Item).href }
                else -> emptyList()
            }
        }
    }

    @Test
    fun `하위 메뉴의 카메라 주소는 관리자에게만 보인다`() {
        assertEquals(true, "/gates/cameras" in hrefs("ROLE_ADMIN"))
        for (role in listOf("ROLE_VIEW", "ROLE_CONTROL")) {
            assertEquals(false, "/gates/cameras" in hrefs(role), role)
        }
    }

    @Test
    fun `카메라 보기는 조회 권한을 포함하는 계정에 보인다`() {
        for (role in listOf("ROLE_VIEW", "ROLE_ADMIN", "ROLE_CONTROL")) {
            assertEquals(true, "/cameras" in hrefs(role), role)
        }
        assertEquals(false, "/cameras" in hrefs("ROLE_NONE"))
    }
}
