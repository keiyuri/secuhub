package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.web.common.IpDisplayUtil
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 모드 변경 화면이 고르지 않은 모드를 그대로 두고, 믿기 어려운 모드는 확인받는지 검증한다. */
@WebMvcTest(GateControlController::class)
@Import(GateControlController::class, IpDisplayUtil::class)
class GateModeChangePageTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var gateControlService: GateControlService

    @MockitoBean
    private lateinit var menuProvider: MenuProvider

    @MockitoBean
    private lateinit var fireGuard: FireCommandGuard

    @MockitoBean
    private lateinit var lastModeGuard: LastModeGuard

    private val lanes = listOf("192.168.0.10" to 1)

    @BeforeEach
    fun setUp() {
        val location = GateLocation(locId = 1L, locName = "본관")
        `when`(gateControlService.findDetailOrNull(7L)).thenReturn(
            GateDetail(
                dtlId = 7L, location = location, group = GateGroup(grpId = 2L, location = location, grpName = "1층"),
                dtlIp = "192.168.0.10", dtlLaneNo = 1, dtlType = 1,
            ),
        )
    }

    private fun submit(user: String, secu: String, vararg more: Pair<String, String>) = mockMvc.post("/gates/details/7/mode") {
        param("userMode", user)
        param("secuMode", secu)
        more.forEach { (name, value) -> param(name, value) }
        with(csrf())
    }

    private fun checkedIds(html: String) =
        Regex("<input[^>]*type=\"radio\"[^>]*>").findAll(html).map { it.value }.filter { it.contains("checked=") }
            .map { Regex("id=\"([^\"]+)\"").find(it)!!.groupValues[1] }.toList()

    @Test
    @WithMockUser
    fun `처음 열면 두 모드 모두 변경 없음이다`() {
        val html = mockMvc.get("/gates/details/7/mode") { with(csrf()) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertEquals(listOf("userMode-NA", "secuMode-NA"), checkedIds(html))
        assertFalse(html.contains("confirmMode"))
    }

    @Test
    @WithMockUser
    fun `아무것도 고르지 않으면 안내하고 보내지 않는다`() {
        val html = submit("NA", "NA").andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertContains(html, "변경할 모드를 선택하세요")
        verify(gateControlService, never()).sendModeChange(anyLong(), anyString(), anyString(), anyString())
    }

    @Test
    @WithMockUser
    fun `유지할 모드를 믿기 어려우면 화재 경고와 함께 확인받은 뒤에만 보낸다`() {
        val warning = LastModeGuard.Warning("모드 경고", listOf("k/1/CCHM"))
        `when`(fireGuard.warning("NAHM", lanes)).thenReturn("화재 경고")
        `when`(lastModeGuard.keepWarning("NAHM", lanes)).thenReturn(warning)

        for (confirmed in listOf(emptyArray(), arrayOf("confirmFire" to "true"), arrayOf("confirmMode" to "k/1/CCHM"))) {
            val html = submit("NA", "HM", *confirmed).andExpect { status { isOk() } }.andReturn().response.contentAsString
            assertContains(html, "화재 경고")
            assertContains(html, "name=\"confirmMode\" value=\"k/1/CCHM\"")
            assertEquals(listOf("userMode-NA", "secuMode-HM"), checkedIds(html))
        }
        verify(gateControlService, never()).sendModeChange(anyLong(), anyString(), anyString(), anyString())

        submit("NA", "HM", "confirmFire" to "true", "confirmMode" to "k/1/CCHM").andExpect { status { is3xxRedirection() } }
        verify(gateControlService).sendModeChange(7L, "NA", "HM", "user")
    }
}
