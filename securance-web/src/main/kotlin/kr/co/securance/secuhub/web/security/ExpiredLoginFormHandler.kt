package kr.co.securance.secuhub.web.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.access.AccessDeniedHandlerImpl
import org.springframework.security.web.csrf.CsrfException

/**
 * 서버 재시작이나 세션 만료 전에 열어 둔 로그인 화면은 CSRF 토큰이 맞지 않아 "권한이 없습니다"(403)가
 * 나온다. 로그인 제출만 로그인 화면으로 다시 보내고, 나머지 거부는 기본 처리(403)를 그대로 따른다.
 */
class ExpiredLoginFormHandler(
    private val fallback: AccessDeniedHandler = AccessDeniedHandlerImpl(),
) : AccessDeniedHandler {

    override fun handle(request: HttpServletRequest, response: HttpServletResponse, exception: AccessDeniedException) {
        val path = request.requestURI.removePrefix(request.contextPath)
        if (exception is CsrfException && request.method == "POST" && path == "/login") {
            response.sendRedirect("${request.contextPath}/login?timeout")
        } else {
            fallback.handle(request, response, exception)
        }
    }
}
