package kr.co.securance.secuhub.web.schedule

import kr.co.securance.secuhub.web.gate.FireCommandGuard
import kr.co.securance.secuhub.web.gate.GateDetailService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.mockito.Mockito.mock
import org.springframework.ui.ExtendedModelMap
import kotlin.test.Test
import kotlin.test.assertSame

class ScheduleFireConfirmFormTest {
    private val controller = ScheduleController(
        mock(TimeZoneService::class.java),
        mock(ScheduleApplyService::class.java),
        mock(GateLocationService::class.java),
        mock(GateGroupService::class.java),
        mock(GateDetailService::class.java),
        mock(MenuProvider::class.java),
        mock(FireCommandGuard::class.java),
    )

    @Test
    fun `화재 확인으로 되돌아온 화면은 선택했던 모드를 유지한다`() {
        val submitted = ScheduleApplyForm(locId = 1, userMode = "CL", secuMode = "HM", userTimezoneId = 3)
        val model = ExtendedModelMap().apply { addAttribute("applyForm", submitted) }

        controller.index(1, null, null, model)

        assertSame(submitted, model.getAttribute("applyForm"))
    }
}
