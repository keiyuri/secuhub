package kr.co.securance.secuhub.web.account

import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.BCRYPT_MAX_BYTES
import kr.co.securance.secuhub.web.security.GateControlReauthService
import kr.co.securance.secuhub.web.security.MaxUtf8Bytes
import org.springframework.security.core.Authentication
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.servlet.mvc.support.RedirectAttributes

data class PasswordForm(
    @field:NotBlank(message = "현재 비밀번호를 입력하세요")
    var currentPassword: String = "",
    @field:Pattern(
        regexp = "^(?=.*[A-Za-z])(?=.*\\d).{8,64}$",
        message = "새 비밀번호는 영문자와 숫자를 포함해 8자 이상 64자 이하여야 합니다",
    )
    @field:MaxUtf8Bytes(BCRYPT_MAX_BYTES, message = "비밀번호가 너무 깁니다. 한글이 섞이면 더 짧게 정하세요")
    var newPassword: String = "",
    var confirmPassword: String = "",
)

@Service
class PasswordChangeService(
    private val userRepository: AppUserRepository,
    private val passwordEncoder: PasswordEncoder,
    // 현재 비밀번호 대조에도 재인증과 같은 시도 횟수 제한을 건다(열린 세션을 이용한 추측 방지).
    private val reauthService: GateControlReauthService,
) {
    /** @return 바꾸지 못한 이유. 성공하면 null. */
    @Transactional
    fun change(userId: String, form: PasswordForm): String? {
        if (form.newPassword != form.confirmPassword) return "새 비밀번호 확인이 일치하지 않습니다."
        if (form.newPassword == form.currentPassword) return "새 비밀번호는 현재 비밀번호와 달라야 합니다."
        if (!reauthService.verify(userId, form.currentPassword)) {
            return "현재 비밀번호가 맞지 않거나, 반복 실패로 잠시 제한되었습니다."
        }
        val user = userRepository.findById(userId).orElseThrow { NoSuchElementException("사용자를 찾을 수 없습니다.") }
        user.passwordHash = requireNotNull(passwordEncoder.encode(form.newPassword))
        return null
    }
}

/** 로그인한 사용자가 자기 비밀번호만 바꾼다. */
@Controller
@RequestMapping("/account/password")
class PasswordController(
    private val passwordChangeService: PasswordChangeService,
    private val menuProvider: MenuProvider,
) {
    @GetMapping
    fun form(authentication: Authentication?, model: Model): String {
        if (authentication == null) return "redirect:/login"
        populate(model)
        model.addAttribute("form", PasswordForm())
        return "account/password"
    }

    @PostMapping
    fun change(
        authentication: Authentication?,
        @Validated @ModelAttribute("form") form: PasswordForm,
        binding: BindingResult,
        model: Model,
        redirectAttributes: RedirectAttributes,
        request: HttpServletRequest,
    ): String {
        if (authentication == null) return "redirect:/login"
        val failure = if (binding.hasErrors()) {
            binding.allErrors.first().defaultMessage
        } else {
            passwordChangeService.change(authentication.name, form)
        }
        if (failure == null) {
            // 비밀번호는 쿠키가 샜다고 의심할 때도 바꾼다. 세션 ID를 그대로 두면 훔친 쿠키가 계속 통한다.
            if (request.getSession(false) != null) request.changeSessionId()
            redirectAttributes.addFlashAttribute("message", "비밀번호를 변경했습니다.")
            return "redirect:/account/password"
        }
        populate(model)
        model.addAttribute("errorMessage", failure)
        return "account/password"
    }

    private fun populate(model: Model) {
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "비밀번호 변경")
    }
}
