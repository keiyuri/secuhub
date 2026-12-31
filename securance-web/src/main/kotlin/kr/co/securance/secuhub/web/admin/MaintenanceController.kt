package kr.co.securance.secuhub.web.admin

import kr.co.securance.secuhub.domain.config.RetentionSwitch
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

/** DB 정리(보존 기간이 지난 기록의 자동 영구 삭제)를 실행할지 관리자가 선택하는 화면. */
@Controller
@RequestMapping("/admin/maintenance")
class MaintenanceController(
    private val retentionSwitch: RetentionSwitch,
    private val scopeProvider: AccessScopeProvider,
    private val menuProvider: MenuProvider,
    @Value("\${securance.scheduler.retention-days:365}") private val retentionDays: Long,
    /** false면 정리 잡 자체가 등록되지 않아 화면의 선택과 무관하게 실행되지 않는다. */
    @Value("\${securance.scheduler.retention-enabled:true}") private val jobAllowed: Boolean,
) {
    private val logger = LoggerFactory.getLogger(MaintenanceController::class.java)

    @GetMapping
    fun view(model: Model): String {
        val setting = runCatching { retentionSwitch.current() }
            .onFailure { logger.error("[Retention] 정리 실행 설정 조회 실패", it) }
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "DB 정리")
        model.addAttribute("available", setting.isSuccess)
        model.addAttribute("setting", setting.getOrNull())
        model.addAttribute("enabled", setting.getOrNull()?.value == "Y")
        model.addAttribute("retentionDays", retentionDays)
        model.addAttribute("jobAllowed", jobAllowed)
        return "admin/maintenance"
    }

    @PostMapping
    fun change(
        @RequestParam enabled: Boolean,
        redirect: RedirectAttributes,
    ): String {
        // 삭제 대상이 전체 게이트의 기록이므로 권한 범위가 제한된 관리자는 바꿀 수 없다.
        scopeProvider.requireUnrestricted()
        val userId = SecurityContextHolder.getContext().authentication?.name ?: "unknown"
        runCatching { retentionSwitch.change(enabled, userId) }
            .onSuccess {
                redirect.addFlashAttribute("message", if (enabled) "자동 삭제를 켰습니다." else "자동 삭제를 껐습니다.")
            }
            .onFailure {
                logger.error("[Retention] 정리 실행 설정 저장 실패", it)
                redirect.addFlashAttribute("error", "설정을 저장하지 못했습니다. 서버 로그를 확인해 주세요.")
            }
        return "redirect:/admin/maintenance"
    }
}
