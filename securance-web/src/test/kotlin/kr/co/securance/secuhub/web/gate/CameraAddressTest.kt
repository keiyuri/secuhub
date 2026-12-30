package kr.co.securance.secuhub.web.gate

import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CameraAddressTest {
    @Test
    fun `빈 주소는 NA가 되고 허용 형식만 받는다`() {
        assertEquals("NA", CameraAddressService.normalize("  "))
        assertEquals("rtsp://10.0.0.1:554/live", CameraAddressService.normalize(" rtsp://10.0.0.1:554/live "))
        for (bad in listOf("10.0.0.1", "file:///etc/passwd", "javascript:alert(1)", "rtsp://" + "a".repeat(200))) {
            assertFailsWith<IllegalArgumentException> { CameraAddressService.normalize(bad) }
        }
    }

    private val service = spy(CameraAddressService(mock(JdbcTemplate::class.java)))

    @AfterTest
    fun clearLogin() = SecurityContextHolder.clearContext()

    private fun login(role: String) {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("u", "p", role)
    }

    @Test
    fun `카메라 보기 대상은 주소가 있는 같은 종류만이고 조회 권한이 없으면 비운다`() {
        doReturn(
            listOf(
                CameraRow("group", 1, "g1", "rtsp://10.0.0.1/a"),
                CameraRow("group", 2, "g2", ""),
                CameraRow("gate", 3, "d1", "rtsp://10.0.0.1/b"),
            ),
        ).`when`(service).list()

        login("ROLE_VIEW")
        assertEquals(setOf(1L), service.idsWithCamera("group"))
        assertEquals(setOf(3L), service.idsWithCamera("gate"))

        // 조회 권한 플래그가 꺼져 있어도 관리·제어 계정은 영상을 열 수 있다(권한 계층).
        login("ROLE_ADMIN")
        assertEquals(setOf(1L), service.idsWithCamera("group"))
        login("ROLE_CONTROL")
        assertEquals(setOf(3L), service.idsWithCamera("gate"))

        login("ROLE_NONE")
        assertEquals(emptySet(), service.idsWithCamera("group"))
    }

    @Test
    fun `카메라 주소를 읽지 못해도 목록 화면은 열리게 빈 대상을 돌려준다`() {
        doThrow(IllegalStateException("no column")).`when`(service).list()
        login("ROLE_VIEW")

        assertEquals(emptySet(), service.idsWithCamera("group"))
    }
}
