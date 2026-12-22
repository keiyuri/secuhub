package kr.co.securance.secuhub.web.account

import kr.co.securance.secuhub.domain.entity.AppUser
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import kr.co.securance.secuhub.web.security.GateControlReauthService
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasswordChangeServiceTest {
    private val encoder = BCryptPasswordEncoder(4)
    private val repository = mock(AppUserRepository::class.java)
    private val reauth = mock(GateControlReauthService::class.java)
    private val service = PasswordChangeService(repository, encoder, reauth)
    private val user = AppUser(userId = "kim", passwordHash = "old-hash", userName = "김")

    @Test
    fun `현재 비밀번호가 맞고 확인이 일치하면 해시를 바꾼다`() {
        `when`(reauth.verify("kim", "current1a")).thenReturn(true)
        `when`(repository.findById("kim")).thenReturn(Optional.of(user))

        assertNull(service.change("kim", PasswordForm("current1a", "nextpass2", "nextpass2")))
        assertTrue(encoder.matches("nextpass2", user.passwordHash))
    }

    @Test
    fun `현재 비밀번호가 틀리거나 확인이 다르거나 같은 비밀번호면 바꾸지 않는다`() {
        `when`(reauth.verify("kim", "wrongpw1")).thenReturn(false)

        assertNotNull(service.change("kim", PasswordForm("wrongpw1", "nextpass2", "nextpass2")))
        assertNotNull(service.change("kim", PasswordForm("current1a", "nextpass2", "nextpass3")))
        assertNotNull(service.change("kim", PasswordForm("current1a", "current1a", "current1a")))
        assertEquals("old-hash", user.passwordHash)
    }
}
