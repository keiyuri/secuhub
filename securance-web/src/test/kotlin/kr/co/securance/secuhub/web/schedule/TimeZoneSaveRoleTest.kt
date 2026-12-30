package kr.co.securance.secuhub.web.schedule

import kr.co.securance.secuhub.web.gate.FireCommandGuard
import kr.co.securance.secuhub.web.gate.GateDetailService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.gate.LastModeGuard
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.ui.ExtendedModelMap
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** 저장과 전송의 분리 — 전송은 제어 권한이 있을 때만 한다. */
class TimeZoneSaveRoleTest {
    private val service = mock(TimeZoneService::class.java)
    private val controller = ScheduleController(
        service,
        mock(ScheduleApplyService::class.java),
        mock(GateLocationService::class.java),
        mock(GateGroupService::class.java),
        mock(GateDetailService::class.java),
        mock(MenuProvider::class.java),
        mock(FireCommandGuard::class.java),
        mock(LastModeGuard::class.java),
    )
    private val form = TimeZoneForm(timezoneName = "야간")

    @AfterTest
    fun clear() = SecurityContextHolder.clearContext()

    private fun loginAs(role: String) {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("user", "", role)
    }

    /** create/update에 넘긴 마지막 인자(send). */
    private fun sendFlags(): List<Any?> =
        mockingDetails(service).invocations
            .filter { it.method.name == "create" || it.method.name == "update" }
            .map { it.arguments.last() }

    private fun save(): List<String> = listOf(
        RedirectAttributesModelMap().also { controller.createTimezone(form, BeanPropertyBindingResult(form, "f"), it) },
        RedirectAttributesModelMap().also { controller.updateTimezone(1, form, BeanPropertyBindingResult(form, "f"), it) },
    ).map { it.flashAttributes["message"] as String }

    @Test
    fun `제어 권한이 없는 관리자는 전송 없이 저장하고 동기화가 필요하다고 안내받는다`() {
        loginAs("ROLE_ADMIN")

        save().forEach { assertContains(it, "보내지 않았") }

        assertEquals(listOf<Any?>(false, false), sendFlags())
    }

    @Test
    fun `제어 권한이 있으면 저장과 함께 전송한다`() {
        loginAs("ROLE_CONTROL")

        save().forEach { assertContains(it, "전송") }

        assertEquals(listOf<Any?>(true, true), sendFlags())
    }

    @Test
    fun `화면은 제어 권한 여부를 전달한다`() {
        for ((role, expected) in listOf("ROLE_ADMIN" to false, "ROLE_CONTROL" to true)) {
            loginAs(role)
            val model = ExtendedModelMap()
            controller.index(null, null, null, model)
            assertEquals(expected, model.getAttribute("canControl"))
        }
    }
}
