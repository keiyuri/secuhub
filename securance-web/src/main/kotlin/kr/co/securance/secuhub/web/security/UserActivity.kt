package kr.co.securance.secuhub.web.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import org.springframework.context.event.EventListener
import org.springframework.http.MediaType
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import org.springframework.web.servlet.HandlerInterceptor
import tools.jackson.databind.ObjectMapper
import java.time.Clock

/**
 * 세션 만료(`server.servlet.session.timeout`)만으로는 자리 비움을 알 수 없다 — 대시보드 게이트 트리와
 * 배치도의 주기 조회, 카메라의 keepalive가 화면만 열려 있어도 세션을 계속 살려 두기 때문이다.
 * 그래서 화면이 마우스·키보드 입력이 있을 때만 알려 주는 시각을 따로 세션에 둔다.
 *
 * 한 번 자리 비움이 되면 이후 입력으로는 풀리지 않는다. 그렇지 않으면 돌아온 사람(또는 그 자리를
 * 쓰게 된 다른 사람)이 마우스만 움직여도 다시 명령을 보낼 수 있다. 다시 로그인해야 풀린다.
 */
class UserActivityTracker(
    private val idleMinutes: Long,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun isIdle(session: HttpSession): Boolean {
        if (idleMinutes <= 0) return false
        // 입력 기록이 아직 없으면 세션이 만들어진(=로그인 화면을 연) 시각부터 센다.
        val last = session.getAttribute(LAST_INPUT_ATTRIBUTE) as? Long ?: session.creationTime
        return clock.millis() - last >= idleMinutes * 60_000
    }

    /** 사용자 입력을 기록한다. 이미 자리 비움이면 기록하지 않고 false를 돌려준다. */
    fun touch(session: HttpSession): Boolean {
        if (isIdle(session)) return false
        reset(session)
        return true
    }

    fun reset(session: HttpSession) {
        session.setAttribute(LAST_INPUT_ATTRIBUTE, clock.millis())
    }

    companion object {
        const val LAST_INPUT_ATTRIBUTE = "securance.lastUserInputAt"
    }
}

/**
 * 자리를 비웠던 세션의 게이트 상태 변경 요청을 거부한다. 로그아웃시키지는 않는다 — 영상·상태
 * 모니터링은 계속 보이고, 명령만 다시 로그인한 뒤에 보낼 수 있다.
 */
class GateControlIdleInterceptor(
    private val tracker: UserActivityTracker,
    private val objectMapper: ObjectMapper,
) : HandlerInterceptor {

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (request.method !in STATE_CHANGING_METHODS) return true
        val session = request.getSession(false) ?: return true
        if (!tracker.isIdle(session)) return true

        if (request.requestURI.startsWith("/api/")) {
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = "UTF-8"
            response.writer.write(
                objectMapper.writeValueAsString(
                    mapOf(
                        "result" to "REJECTED",
                        "message" to "자리를 비운 시간이 길어 다시 로그인해야 게이트 명령을 보낼 수 있습니다.",
                        "loginRequired" to true,
                    ),
                ),
            )
        } else {
            response.sendRedirect("${safeRedirectPath(request.getHeader("Referer"))}?idleLogin=1")
        }
        return false
    }
}

/** 화면(`user-activity.js`)이 사용자 입력이 있었음을 알리는 창구. */
@RestController
class UserActivityController(private val tracker: UserActivityTracker) {
    @PostMapping("/session/activity")
    fun activity(session: HttpSession): Map<String, Boolean> = mapOf("loginRequired" to !tracker.touch(session))
}

/** 다시 로그인하면 세션 ID만 바뀌고 속성은 남으므로, 로그인 성공 시점에 입력 시각을 새로 잡는다. */
@Component
class UserActivityLoginListener(private val tracker: UserActivityTracker) {
    @EventListener
    fun onLogin(event: InteractiveAuthenticationSuccessEvent) {
        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request ?: return
        tracker.reset(request.getSession(true))
    }
}
