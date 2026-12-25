package kr.co.securance.secuhub.web.control

import kr.co.securance.secuhub.web.menu.MenuProvider
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.ui.ExtendedModelMap
import java.time.LocalDate
import kotlin.test.assertEquals

/** 종료일만 과거로 골라도 시작일이 종료일보다 늦어져 빈 결과가 나오지 않아야 한다. */
class ControlHistoryPeriodTest {
    private val controller = ControlHistoryController(mock(ControlHistoryService::class.java), mock(MenuProvider::class.java))

    private fun period(from: String?, to: String?) = ExtendedModelMap()
        .also { controller.search(null, null, null, null, from, to, 0, it) }
        .let { it["fromDate"] to it["toDate"] }

    @Test
    fun `종료일만 고르면 그날까지 7일을 조회한다`() {
        val to = LocalDate.now().minusDays(30)
        assertEquals<Pair<Any?, Any?>>(to.minusDays(7) to to, period(null, to.toString()))
    }

    @Test
    fun `기간을 고르지 않으면 최근 7일을 조회한다`() {
        val today = LocalDate.now()
        assertEquals<Pair<Any?, Any?>>(today.minusDays(7) to today, period(null, null))
    }
}
