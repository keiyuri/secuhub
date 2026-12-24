package kr.co.securance.secuhub.web.security

import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.LockedException
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.core.Authentication
import org.springframework.security.core.userdetails.UserDetailsPasswordService
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.authentication.WebAuthenticationDetails
import org.springframework.stereotype.Component

/**
 * 비밀번호를 검사하기 전에 [LoginAttemptService]에서 시도 횟수를 예약하는 로그인 provider.
 * 이 빈이 있으면 Spring Security가 기본 [DaoAuthenticationProvider]를 만들지 않으므로 이 경로를 거치지 않는
 * 비밀번호 로그인은 없다.
 */
@Component
class LimitedLoginAuthenticationProvider(
    userDetailsService: UserDetailsService,
    passwordEncoder: PasswordEncoder,
    passwordService: UserDetailsPasswordService,
    private val attempts: LoginAttemptService,
) : DaoAuthenticationProvider(userDetailsService) {

    init {
        setPasswordEncoder(passwordEncoder)
        setUserDetailsPasswordService(passwordService)
    }

    override fun authenticate(authentication: Authentication): Authentication {
        val ip = (authentication.details as? WebAuthenticationDetails)?.remoteAddress
        val ticket = attempts.tryAcquire(authentication.name, ip)
            ?: throw LockedException("로그인 시도가 너무 많아 잠시 제한되었습니다.")
        val result = try {
            super.authenticate(authentication)
        } catch (ex: BadCredentialsException) {
            attempts.fail(ticket)
            throw ex
        } catch (ex: Throwable) {
            attempts.release(ticket)
            throw ex
        }
        attempts.succeed(ticket)
        return result
    }
}
