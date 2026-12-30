package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.entity.DataSend
import kr.co.securance.secuhub.domain.entity.GateLog
import kr.co.securance.secuhub.domain.entity.OprStatus
import kr.co.securance.secuhub.domain.entity.OprStatusId
import kr.co.securance.secuhub.web.Pager
import kr.co.securance.secuhub.web.common.DisplayFormatUtil
import kr.co.securance.secuhub.web.common.ExcelExportService
import kr.co.securance.secuhub.web.common.IpDisplayUtil
import kr.co.securance.secuhub.web.control.ControlHistoryController
import kr.co.securance.secuhub.web.control.ControlHistoryFilter
import kr.co.securance.secuhub.web.control.ControlHistoryService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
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
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 조회 화면과 엑셀에 DB 원본 형식(`202612250905`, ISO의 `T`, `Y/N`)이 그대로 나가지 않는지 실제로 그려 확인한다. */
@WebMvcTest
@Import(
    AccessReportController::class, EventReportController::class, LogReportController::class, GateLogReportController::class,
    ControlHistoryController::class, ExcelExportService::class, IpDisplayUtil::class, DisplayFormatUtil::class, Pager::class,
)
class ReportDisplayFormatTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @MockitoBean private lateinit var accessReportService: AccessReportService
    @MockitoBean private lateinit var eventReportService: EventReportService
    @MockitoBean private lateinit var logReportService: LogReportService
    @MockitoBean private lateinit var gateLogReportService: GateLogReportService
    @MockitoBean private lateinit var controlHistoryService: ControlHistoryService
    @MockitoBean private lateinit var locationService: GateLocationService
    @MockitoBean private lateinit var groupService: GateGroupService
    @MockitoBean private lateinit var menuProvider: MenuProvider

    private val today = LocalDate.now()

    private fun <T : Any> any(type: Class<T>, value: T): T {
        ArgumentMatchers.any(type)
        return value
    }

    private fun <T : Any> page(vararg rows: T) = PageImpl(rows.toList(), PageRequest.of(0, 1), 1234)

    private fun open(url: String) =
        mockMvc.get(url) { with(csrf()) }.andExpect { status { isOk() } }.andReturn().response

    /** 표 본문의 칸 글자. */
    private fun cells(html: String): List<String> =
        Regex("<td[^>]*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL).findAll(html.substringAfter("<tbody>").substringBefore("</tbody>"))
            .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").trim() }.toList()

    private fun excel(url: String): Pair<String, List<String>> {
        val response = open(url)
        WorkbookFactory.create(ByteArrayInputStream(response.contentAsByteArray)).use { book ->
            val formatter = DataFormatter()
            val row = book.getSheetAt(0).getRow(1)
            val name = java.net.URLDecoder.decode(response.getHeader("Content-Disposition")!!.substringAfter("''"), Charsets.UTF_8)
            return name to (0 until row.lastCellNum).map { formatter.formatCellValue(row.getCell(it)) }
        }
    }

    private fun analysis(id: Long, type: String, code: String, resolveYn: String) = DataReceiveAnalysis(
        analId = id, analDate = "202612250905", analTp = type, dtlIp = "192.0.2.1", dtlLaneNo = 1,
        rcvDate = "202612250905", errType = 3, resolveYn = resolveYn,
    ).apply {
        analDataObjectCode = code
        resolveUser = "admin"
        resolveDate = LocalDateTime.of(2026, 12, 25, 9, 7, 31, 500_000_000)
    }

    private val access = OprStatus(OprStatusId("202612250905", 1, "192.0.2.1", 2))
        .apply { userCount = 12345; inCount = 6789; outCount = 5556; doorCount = 1000 }

    @Test
    @WithMockUser
    fun `이용자 통계는 일시와 인원을 읽기 쉽게 보여 준다`() {
        val location = kr.co.securance.secuhub.domain.entity.GateLocation(locId = 1L, locName = "본관")
        `when`(groupService.findAllActiveByLocation(1L))
            .thenReturn(listOf(kr.co.securance.secuhub.domain.entity.GateGroup(grpId = 2L, location = location, grpName = "1층")))
        `when`(accessReportService.search(anyLong(), anyLong(), any(LocalDate::class.java, today), any(LocalDate::class.java, today), anyInt()))
            .thenReturn(AccessReportResult(page(access), 1234567, 7654321, 1000))
        `when`(accessReportService.searchForExport(anyLong(), anyLong(), any(LocalDate::class.java, today), any(LocalDate::class.java, today)))
            .thenReturn(page(access))

        val html = open("/reports/access?locId=1&grpId=2").contentAsString
        assertEquals(listOf("2026-12-25 09:05", "2", "12,345", "6,789", "5,556", "1,000"), cells(html))
        listOf("1,234,567", "7,654,321", "1,234건").forEach { assertContains(html, it) }
        assertEquals(3, Regex("class=\"col-lg-3 col-6\">\\s*<div[^>]*small-box").findAll(html).count(), "요약 상자의 열 너비가 사라지면 한 줄씩 쌓인다")

        val (name, row) = excel("/reports/access/excel?locId=1&grpId=2")
        assertContains(name, Regex("^이용자통계_\\d{14}\\.xlsx$"))
        assertEquals(listOf("2026-12-25 09:05", "1", "2", "12,345", "6,789", "5,556", "1,000"), row)
    }

    @Test
    @WithMockUser
    fun `이벤트 이력은 유형과 해결 여부를 이름으로 보여 준다`() {
        val filter = EventSearchFilter(fromDate = today, toDate = today)
        val rows = page(analysis(1, "PLM", "4E", "N"), analysis(2, "PLM", "4E", "Y"), analysis(3, "NOR", "43", "N"))
        `when`(eventReportService.search(any(EventSearchFilter::class.java, filter), anyInt(), anyInt())).thenReturn(rows)
        `when`(eventReportService.searchForExport(any(EventSearchFilter::class.java, filter))).thenReturn(page(analysis(2, "PLM", "4E", "Y")), page(analysis(3, "NOR", "43", "N")))

        val html = open("/reports/events").contentAsString
        val table = cells(html).chunked(9)
        assertEquals(listOf("2026-12-25 09:05", "문제", "*.*.2.1", "1"), table[0].take(4))
        assertEquals(listOf("미해결", "해결", "-"), table.map { it.last() })
        assertEquals("정상", table[2][1])
        assertContains(html, "1,234건")

        val (_, row) = excel("/reports/events/excel")
        assertEquals(listOf("2026-12-25 09:05", "문제"), row.take(2))
        assertEquals(listOf("해결", "admin", "2026-12-25 09:07"), row.subList(7, 10))
        // "-"는 수식 방지 규칙 때문에 "'-"로 저장되므로 엑셀에서는 비워 둔다.
        assertEquals("", excel("/reports/events/excel").second[7])
    }

    @Test
    @WithMockUser
    fun `통신 로그는 일시와 유형을 읽기 쉽게 보여 준다`() {
        val filter = LogSearchFilter(fromDate = today, toDate = today)
        `when`(logReportService.search(any(LogSearchFilter::class.java, filter), anyInt(), anyInt()))
            .thenReturn(page(LogRow("202612250905", "EVT", "192.0.2.1", 1, "뒤따름")))
        `when`(logReportService.searchForExport(any(LogSearchFilter::class.java, filter))).thenReturn(page(analysis(1, "EVT", "43", "N")))
        `when`(logReportService.buildDescription(any(DataReceiveAnalysis::class.java, analysis(1, "EVT", "43", "N")))).thenReturn("뒤따름")

        val html = open("/reports/logs").contentAsString
        assertEquals(listOf("2026-12-25 09:05", "이벤트", "*.*.2.1", "1", "뒤따름"), cells(html))
        assertContains(html, "1,234건")
        assertEquals(listOf("2026-12-25 09:05", "이벤트"), excel("/reports/logs/excel").second.take(2))
    }

    @Test
    @WithMockUser
    fun `수신 로그는 화면과 엑셀의 일시가 같고 T가 없다`() {
        val filter = GateLogSearchFilter(fromDate = today, toDate = today)
        val log = GateLog(
            dtlIp = "192.0.2.1", dtlLaneNo = 1, eventType = 0, objectCode = 0, code = 1200, errCode = 0, operationMode = 0,
            readerType = 0, readerNumber = 0, doorStatus = 0, functionCode = 0, eventTime = LocalDateTime.of(2026, 12, 25, 9, 5),
        )
        `when`(gateLogReportService.search(any(GateLogSearchFilter::class.java, filter), anyInt(), anyInt())).thenReturn(page(log))
        `when`(gateLogReportService.searchForExport(any(GateLogSearchFilter::class.java, filter))).thenReturn(page(log))

        val html = open("/reports/gate-logs").contentAsString
        assertEquals("2026-12-25 09:05:00", cells(html).first())
        assertContains(html, "1,234건")
        val row = excel("/reports/gate-logs/excel").second
        assertEquals("2026-12-25 09:05:00", row.first())
        assertEquals("1200", row[4], "코드는 건수가 아니므로 쉼표를 넣지 않는다")
    }

    @Test
    @WithMockUser
    fun `제어 이력은 같은 분의 명령을 구분하도록 초까지 보여 준다`() {
        val filter = ControlHistoryFilter(fromDate = today, toDate = today)
        val send = DataSend(sndDate = "20261225090531", dtlIp = "192.0.2.1", dtlLaneNo = 1, sndYn = "Y", chkYn = "N")
        `when`(controlHistoryService.search(any(ControlHistoryFilter::class.java, filter), anyInt(), anyInt())).thenReturn(page(send))

        val html = open("/control/history").contentAsString
        val row = cells(html)
        assertEquals("2026-12-25 09:05:31", row[0])
        assertEquals(listOf("전송됨", "대기"), row.subList(4, 6))
        assertContains(html, "1,234건")
        assertFalse(html.contains("20261225090531"))
    }
}
