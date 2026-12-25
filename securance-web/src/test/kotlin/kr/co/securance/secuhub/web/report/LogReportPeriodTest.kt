package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.web.common.ExcelExportService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.ui.ExtendedModelMap
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 과거 종료일을 골랐을 때 시작일이 종료일보다 늦어져 빈 결과가 나오지 않아야 한다. */
class LogReportPeriodTest {
    private val controller = LogReportController(
        mock(LogReportService::class.java), mock(GateLocationService::class.java), mock(GateGroupService::class.java),
        mock(ExcelExportService::class.java), mock(MenuProvider::class.java),
    )

    private fun open(from: String?, to: String?) =
        ExtendedModelMap().also { controller.search(null, null, null, null, from, to, 0, it) }

    private fun period(model: ExtendedModelMap) = model["fromDate"] to model["toDate"]

    @Test
    fun `기간을 고르지 않으면 레거시와 같이 전일부터 내일까지 조회한다`() {
        val today = LocalDate.now()
        assertEquals<Pair<Any?, Any?>>(today.minusDays(1) to today.plusDays(1), period(open(null, null)))
    }

    @Test
    fun `종료일만 과거로 고르면 시작일도 종료일에 맞춘다`() {
        val to = LocalDate.now().minusDays(30)
        assertEquals<Pair<Any?, Any?>>(to.minusDays(2) to to, period(open(null, to.toString())))
    }

    @Test
    fun `3개월을 넘겨 되돌릴 때도 시작일은 종료일보다 앞선다`() {
        val to = LocalDate.now().minusDays(30)
        val model = open(to.minusMonths(4).toString(), to.toString())
        assertNotNull(model["error"])
        assertEquals<Pair<Any?, Any?>>(to.minusDays(2) to to, period(model))
    }
}
