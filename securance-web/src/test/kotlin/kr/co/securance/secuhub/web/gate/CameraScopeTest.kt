package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScope
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.Mockito.never
import org.mockito.Mockito.anyLong
import org.mockito.Mockito.anyString
import org.springframework.security.access.AccessDeniedException
import org.springframework.ui.ExtendedModelMap
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CameraScopeTest {
    private val rows = listOf(
        CameraRow("group", 10, "내 그룹", "", locId = 1, grpId = 10),
        CameraRow("group", 20, "다른 그룹", "rtsp://10.0.0.2/live", locId = 2, grpId = 20),
    )
    private val service = mock(CameraAddressService::class.java).also { `when`(it.list()).thenReturn(rows) }
    private val controller = CameraController(service, mock(MenuProvider::class.java), scopeProviderOf(AccessScope(setOf(1L), null)))

    @Test
    fun `목록에는 권한 범위의 카메라만 보인다`() {
        val model = ExtendedModelMap()
        controller.list(model)

        assertEquals(listOf(rows[0]), model.getAttribute("rows"))
    }

    @Test
    fun `범위 밖 대상의 주소 저장은 거부한다`() {
        assertFailsWith<AccessDeniedException> {
            controller.save("group", 20, "rtsp://10.0.0.9/live", null, RedirectAttributesModelMap())
        }
        verify(service, never()).save(anyString(), anyLong(), anyString(), anyString())
    }
}
