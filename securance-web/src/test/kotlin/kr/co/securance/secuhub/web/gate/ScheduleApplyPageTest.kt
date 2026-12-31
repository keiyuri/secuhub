package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.common.IpDisplayUtil
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.schedule.ScheduleApplyForm
import kr.co.securance.secuhub.web.schedule.ScheduleApplyService
import kr.co.securance.secuhub.web.schedule.ScheduleController
import kr.co.securance.secuhub.web.schedule.TimeZoneService
import org.junit.jupiter.api.Test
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

/** 예약 적용 화면의 기본 선택과 확인란 위치. 최소 앱 설정이 이 패키지에만 있어 여기에 둔다. */
@WebMvcTest(ScheduleController::class)
@Import(ScheduleController::class, IpDisplayUtil::class)
class ScheduleApplyPageTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean private lateinit var timeZoneService: TimeZoneService
    @MockitoBean private lateinit var scheduleApplyService: ScheduleApplyService
    @MockitoBean private lateinit var locationService: GateLocationService
    @MockitoBean private lateinit var groupService: GateGroupService
    @MockitoBean private lateinit var detailService: GateDetailService
    @MockitoBean private lateinit var menuProvider: MenuProvider
    @MockitoBean private lateinit var fireGuard: FireCommandGuard
    @MockitoBean private lateinit var lastModeGuard: LastModeGuard

    private fun page(vararg flash: Pair<String, Any>) = mockMvc.get("/schedule") {
        param("locId", "1")
        flash.forEach { (name, value) -> flashAttr(name, value) }
        with(csrf())
    }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun form(html: String, action: String) = html.substringAfter("action=\"$action\"").substringBefore("</form>")

    private fun selected(html: String, name: String) =
        Regex("<option value=\"(\\w*)\" selected").find(html.substringAfter("name=\"$name\"").substringBefore("</select>"))?.groupValues?.get(1)

    @Test
    @WithMockUser(roles = ["CONTROL"])
    fun `처음 열면 두 모드 모두 변경 없음이다`() {
        val apply = form(page(), "/schedule/apply")
        assertEquals("NA" to "NA", selected(apply, "userMode") to selected(apply, "secuMode"))
        assertFalse(apply.contains("confirmMode"))
    }

    @Test
    @WithMockUser(roles = ["CONTROL"])
    fun `적용의 모드 확인란은 적용 폼에만 보인다`() {
        val html = page(
            "applyForm" to ScheduleApplyForm(locId = 1, secuMode = "HM"),
            "applyModeWarning" to LastModeGuard.Warning("모드 경고", listOf("k/1/CCHM")),
        )
        assertContains(form(html, "/schedule/apply"), "name=\"confirmMode\" value=\"k/1/CCHM\"")
        assertFalse(form(html, "/schedule/reset").contains("confirmMode"))
    }

    @Test
    @WithMockUser(roles = ["CONTROL"])
    fun `비운 타임존 확인란은 적용 폼에만 보인다`() {
        val submitted = ScheduleApplyForm(locId = 1, userMode = "CC", secuMode = "LM")
        val html = page("applyForm" to submitted, "blankTimezone" to submitted.blankTimezone!!)
        val apply = form(html, "/schedule/apply")
        assertContains(apply, "name=\"confirmBlank\" value=\"USER,SECU\"")
        assertContains(apply, "기존 예약이 지워질 수 있습니다")
        assertFalse(form(html, "/schedule/reset").contains("confirmBlank"))
        assertFalse(page().contains("confirmBlank"))
    }

    @Test
    @WithMockUser(roles = ["CONTROL"])
    fun `운영 모드 없이 운영 타임존을 적용하면 안내한다`() {
        mockMvc.post("/schedule/apply") {
            param("locId", "1")
            param("userMode", "NA")
            param("secuMode", "HM")
            param("userTimezoneId", "3")
            with(csrf())
        }.andExpect {
            status { is3xxRedirection() }
            flash { attribute("errorMessage", "운영모드 타임존에 적용할 운영 모드를 선택하세요") }
        }
    }
}
