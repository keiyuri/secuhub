package kr.co.securance.secuhub.web.security

import kr.co.securance.secuhub.domain.repository.AppUserRepository
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.InternalAuthenticationServiceException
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
    private val users: AppUserRepository,
) : DaoAuthenticationProvider(userDetailsService) {

    init {
        setPasswordEncoder(passwordEncoder)
        setUserDetailsPasswordService(passwordService)
    }

    override fun authenticate(authentication: Authentication): Authentication {
        val ip = (authentication.details as? WebAuthenticationDetails)?.remoteAddress
        val ticket = attempts.tryAcquire(accountOf(authentication.name), ip)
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

    /**
     * 실패 횟수를 셀 계정. DB는 collation에 따라 다른 문자열을 같은 아이디로 보므로(general_ci에서 'ı'='i', 'ſ'='s')
     * 입력값으로 세면 글자를 바꿔 가며 잠금을 피할 수 있다. 그래서 DB가 찾은 아이디로 센다. 없는 아이디는 입력값으로 센다.
     */
    private fun accountOf(username: String): String = try {
        users.findStoredUserId(username) ?: username
    } catch (ex: Exception) {
        // DB 장애를 인증 예외로 바꾸지 않으면 로그인 화면 대신 500이 나간다.
        throw InternalAuthenticationServiceException(ex.message, ex)
    }
}
