package kr.co.securance.secuhub.web.schedule

import kr.co.securance.secuhub.web.gate.FireCommandGuard
import kr.co.securance.secuhub.web.gate.GateDetailService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.gate.LastModeGuard
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.ui.ExtendedModelMap
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ScheduleFireConfirmFormTest {
    private val applyService = mock(ScheduleApplyService::class.java)
    private val fireGuard = mock(FireCommandGuard::class.java)
    private val lastModeGuard = mock(LastModeGuard::class.java)
    private val controller = ScheduleController(
        mock(TimeZoneService::class.java),
        applyService,
        mock(GateLocationService::class.java),
        mock(GateGroupService::class.java),
        mock(GateDetailService::class.java),
        mock(MenuProvider::class.java),
        fireGuard,
        lastModeGuard,
    )

    @Test
    fun `화재 확인으로 되돌아온 화면은 선택했던 모드를 유지한다`() {
        val submitted = ScheduleApplyForm(locId = 1, userMode = "CL", secuMode = "HM", userTimezoneId = 3)
        val model = ExtendedModelMap().apply { addAttribute("applyForm", submitted) }

        controller.index(1, null, null, model)

        assertSame(submitted, model.getAttribute("applyForm"))
    }

    @Test
    fun `예약 해제는 화재와 모드 경고를 모두 확인받은 뒤에만 보낸다`() {
        val location = GateLocation(locId = 1L, locName = "본관")
        val gate = GateDetail(
            dtlId = 1L, location = location, group = GateGroup(grpId = 2L, location = location, grpName = "1층"),
            dtlIp = "10.0.0.1", dtlLaneNo = 1, dtlType = 1,
        )
        val lanes = listOf("10.0.0.1" to 1)
        val warning = LastModeGuard.Warning("모드 경고", listOf("10.0.0.1/1"))
        `when`(applyService.targets(1L, null, null)).thenReturn(listOf(gate))
        `when`(fireGuard.warning("NANA", lanes)).thenReturn("화재 경고")
        `when`(lastModeGuard.warning(lanes)).thenReturn(warning)
        val form = ScheduleApplyForm(locId = 1L)

        // 하나만 확인해도 두 경고가 함께 다시 보여야 다음 전송에서 둘 다 확인할 수 있다.
        for ((fire, mode) in listOf(false to null, true to null, false to warning.laneKeys)) {
            val redirect = RedirectAttributesModelMap()
            controller.reset(form, redirect, confirmFire = fire, confirmMode = mode)
            assertEquals("화재 경고", redirect.flashAttributes["fireWarning"])
            assertEquals(warning, redirect.flashAttributes["modeWarning"])
        }
        verify(applyService, never()).resetMode(1L, null, null, "system")

        controller.reset(form, RedirectAttributesModelMap(), confirmFire = true, confirmMode = warning.laneKeys)
        verify(applyService).resetMode(1L, null, null, "system")
    }

    @Test
    fun `예약 적용은 고르지 않은 모드의 경고를 확인받은 뒤에만 보낸다`() {
        val location = GateLocation(locId = 1L, locName = "본관")
        val gate = GateDetail(
            dtlId = 1L, location = location, group = GateGroup(grpId = 2L, location = location, grpName = "1층"),
            dtlIp = "10.0.0.1", dtlLaneNo = 1, dtlType = 1,
        )
        val lanes = listOf("10.0.0.1" to 1)
        val warning = LastModeGuard.Warning("모드 경고", listOf("10.0.0.1/1/CCHM"))
        `when`(applyService.targets(1L, null, null)).thenReturn(listOf(gate))
        `when`(lastModeGuard.keepWarning("NAHM", lanes)).thenReturn(warning)
        val form = ScheduleApplyForm(locId = 1L, secuMode = "HM")
        val binding = org.springframework.validation.BeanPropertyBindingResult(form, "applyForm")

        val redirect = RedirectAttributesModelMap()
        controller.apply(form, binding, redirect)
        assertEquals(warning, redirect.flashAttributes["applyModeWarning"])
        // 해제 폼에 같은 확인란이 보이면 적용의 확인으로 해제가 나갈 수 있다.
        assertEquals(null, redirect.flashAttributes["modeWarning"])
        assertSame(form, redirect.flashAttributes["applyForm"])
        verify(applyService, never()).applyMode(form, "system")

        controller.apply(form, binding, RedirectAttributesModelMap(), confirmMode = warning.laneKeys, confirmBlank = "USER,SECU")
        verify(applyService).applyMode(form, "system")
    }

    @Test
    fun `고르지 않은 타임존은 지워질 수 있음을 확인받은 뒤에만 보낸다`() {
        fun send(form: ScheduleApplyForm, confirmBlank: String): Any? {
            val redirect = RedirectAttributesModelMap()
            val binding = org.springframework.validation.BeanPropertyBindingResult(form, "applyForm")
            controller.apply(form, binding, redirect, confirmBlank = confirmBlank)
            return redirect.flashAttributes["blankTimezone"]
        }
        val none = ScheduleApplyForm(locId = 1L, userMode = "CC", secuMode = "LM")
        val userOnly = none.copy(userTimezoneId = 3)

        assertEquals("운영모드 타임존과 보안모드 타임존", (send(none, "") as ScheduleApplyForm.BlankTimezone).names)
        assertEquals("보안모드 타임존", (send(userOnly, "") as ScheduleApplyForm.BlankTimezone).names)
        // 확인한 뒤 다른 타임존을 비웠으면 다시 묻는다.
        assertEquals("USER,SECU", (send(none, "SECU") as ScheduleApplyForm.BlankTimezone).key)
        verify(applyService, never()).applyMode(none, "system")
        verify(applyService, never()).applyMode(userOnly, "system")

        assertEquals(null, send(userOnly, "SECU"))
        verify(applyService).applyMode(userOnly, "system")
        val both = userOnly.copy(secuTimezoneId = 4)
        assertEquals(null, send(both, ""))
        verify(applyService).applyMode(both, "system")
    }
}
