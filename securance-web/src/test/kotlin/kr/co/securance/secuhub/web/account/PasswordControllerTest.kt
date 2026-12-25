package kr.co.securance.secuhub.web.account

import kr.co.securance.secuhub.web.menu.MenuProvider
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PasswordControllerTest {
    private val service = mock(PasswordChangeService::class.java)
    private val mockMvc = MockMvcBuilders
        .standaloneSetup(PasswordController(service, mock(MenuProvider::class.java)))
        .build()
    private val form = PasswordForm("old-pass1", "new-pass1", "new-pass1")

    private fun submit(session: MockHttpSession) = mockMvc.post("/account/password") {
        this.session = session
        principal = UsernamePasswordAuthenticationToken("kim", null, emptyList())
        param("currentPassword", form.currentPassword)
        param("newPassword", form.newPassword)
        param("confirmPassword", form.confirmPassword)
    }

    @Test
    fun `비밀번호를 바꾸면 세션 ID가 바뀌어 훔친 옛 쿠키를 쓸 수 없다`() {
        val session = MockHttpSession()
        val before = session.id

        submit(session).andExpect { redirectedUrl("/account/password") }

        assertNotEquals(before, session.id)
    }

    @Test
    fun `비밀번호를 바꾸지 못하면 세션 ID를 그대로 둔다`() {
        `when`(service.change("kim", form)).thenReturn("현재 비밀번호가 맞지 않습니다.")
        val session = MockHttpSession()
        val before = session.id

        submit(session).andExpect { status { isOk() } }

        assertEquals(before, session.id)
    }
}
