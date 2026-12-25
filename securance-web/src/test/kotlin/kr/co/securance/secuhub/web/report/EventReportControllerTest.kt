package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.web.common.ExcelExportService
import kr.co.securance.secuhub.web.common.DisplayFormatUtil
import kr.co.securance.secuhub.web.common.IpDisplayUtil
import kr.co.securance.secuhub.web.Pager
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 이벤트 이력의 "장애만 보기" — 대시보드 링크로 들어왔을 때의 기간·표시와 조건 유지를 확인한다. */
@WebMvcTest(EventReportController::class)
@Import(EventReportController::class, IpDisplayUtil::class, DisplayFormatUtil::class, Pager::class)
class EventReportControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @MockitoBean private lateinit var eventReportService: EventReportService
    @MockitoBean private lateinit var locationService: GateLocationService
    @MockitoBean private lateinit var groupService: GateGroupService
    @MockitoBean private lateinit var excelExportService: ExcelExportService
    @MockitoBean private lateinit var menuProvider: MenuProvider

    private fun open(url: String): Pair<EventSearchFilter, String> {
        val row = DataReceiveAnalysis(
            analId = 7L, analDate = "202612240000", analTp = "PLM", dtlIp = "192.0.2.1", dtlLaneNo = 1,
            rcvDate = "202612240000", errType = 3, resolveYn = "N",
        ).apply { analDataObjectCode = "4E" }
        `when`(eventReportService.search(anyFilter(), anyInt(), anyInt()))
            .thenReturn(PageImpl(listOf(row), PageRequest.of(0, 1), 3))
        val result = mockMvc.get(url) { with(csrf()) }.andExpect { status { isOk() } }.andReturn()
        return result.modelAndView!!.model["filter"] as EventSearchFilter to result.response.contentAsString
    }

    @Test
    @WithMockUser
    fun `장애만 보기로 열면 대시보드와 같은 기간을 쓰고 조건을 링크에 유지하며 장애 내용을 보여 준다`() {
        val (filter, html) = open("/reports/events?resolveYn=N&faultOnly=true")

        assertEquals(true, filter.faultOnly)
        assertEquals(LocalDate.now().minusDays(7), filter.fromDate)
        assertContains(html, Regex("<input[^>]*name=\"faultOnly\"[^>]*checked"))
        assertContains(html, Regex("/reports/events/excel\\?[^\"]*faultOnly=true"))
        assertContains(html, Regex("/reports/events\\?[^\"]*faultOnly=true[^\"]*page=1"))
        assertContains(html, "게이트 전원이 꺼졌거나")
    }

    @Test
    @WithMockUser
    fun `조건 없이 열면 기존과 같이 전체를 보여 준다`() {
        val (filter, html) = open("/reports/events")

        assertEquals(false, filter.faultOnly)
        assertEquals(LocalDate.now().minusDays(6), filter.fromDate)
        assertFalse(html.contains(Regex("<input[^>]*name=\"faultOnly\"[^>]*checked")))
    }

    private fun anyFilter(): EventSearchFilter {
        ArgumentMatchers.any(EventSearchFilter::class.java)
        return EventSearchFilter(fromDate = LocalDate.now(), toDate = LocalDate.now())
    }
}
