package kr.co.securance.secuhub.web.license

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.security.core.Authentication
import org.springframework.security.web.authentication.session.SessionAuthenticationException
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.web.filter.OncePerRequestFilter
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

class ClientLimitExceededException(val maxClients: Int) :
    SessionAuthenticationException("등록 가능한 클라이언트 수($maxClients)를 넘었습니다.")

/**
 * 접속을 허용하는 클라이언트 IP 목록. 한 줄에 주소 하나를 등록한 순서대로 둔다(`#`은 주석).
 * 관리자가 파일에서 줄을 지우면 자리가 비도록 부를 때마다 다시 읽는다.
 */
class ClientRegistry(private val file: Path, private val licenseService: LicenseService) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val DEFAULT_FILE = "./data/clients.ctlg"
    }

    /** 마지막으로 읽는 데 성공한 목록. 한 번도 읽지 못했으면 null이다. */
    private var lastRead: List<String>? = null
    private var readFailing = false

    /**
     * 편집기가 파일을 잡고 있는 순간처럼 잠시 읽지 못하면 마지막으로 읽은 목록을 쓴다. 이 목록은 모든 요청과 대시보드
     * 요약이 읽으므로, 예외를 그대로 던지면 그동안 화면 전체가 멈춘다. 한 번도 읽지 못했으면 예외를 던진다 — 빈 목록으로
     * 보면 한도를 넘은 주소까지 허용한다.
     */
    @Synchronized
    fun registered(): List<String> =
        try {
            read().also {
                lastRead = it
                readFailing = false
            }
        } catch (e: IOException) {
            val previous = lastRead ?: throw e
            // 요청마다 불리므로 실패가 이어지는 동안 한 번만 남긴다.
            if (!readFailing) log.warn("접속 클라이언트 목록을 읽지 못해 마지막 목록({}건)을 씁니다: {}", previous.size, e.toString())
            readFailing = true
            previous
        }

    // `#` 없이 메모를 덧붙인 줄은 첫 단어만 주소로 본다. 통째로 읽으면 그 PC가 자리를 하나 더 쓴다.
    // 관리자가 편집기로 고친 파일(BOM, 다른 인코딩의 주석) 때문에 모든 접속이 실패하지 않게 바이트로 읽어 푼다.
    private fun read(): List<String> =
        if (!Files.exists(file)) emptyList()
        else String(Files.readAllBytes(file), Charsets.UTF_8).removePrefix("\uFEFF").lineSequence()
            .map { normalize(it.substringBefore('#').trim().substringBefore(' ').substringBefore('\t')) }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

    // IPv6는 표기가 여러 가지라 한 형태로 맞춘다. ':'가 있는 문자열은 이름 조회(DNS) 없이 해석된다.
    private fun normalize(address: String): String =
        if (':' in address) runCatching { InetAddress.getByName(address).hostAddress }.getOrDefault(address) else address

    /** 등록돼 있거나 새로 등록할 자리가 있는지. 라이선스 한도가 줄면 먼저 등록한 주소만 남긴다. */
    @Synchronized
    fun canConnect(address: String): Boolean {
        val addresses = registered()
        val index = addresses.indexOf(normalize(address))
        // 기본 한도 안의 주소는 라이선스를 볼 필요가 없다(모든 요청에서 불린다).
        val position = if (index >= 0) index else addresses.size
        if (position < LicenseService.DEFAULT_MAX_CLIENTS) return true
        return position < licenseService.status().maxClients
    }

    /** 접속을 허용하면 true. 처음 보는 주소는 자리가 있을 때 등록한다. */
    @Synchronized
    fun register(address: String): Boolean {
        if (!canConnect(address)) return false
        val normalized = normalize(address)
        if (normalized !in registered()) {
            file.toAbsolutePath().parent?.let(Files::createDirectories)
            // 손으로 고친 파일이 줄바꿈 없이 끝나도 앞 주소에 이어 붙지 않게 한다.
            val unterminated = Files.exists(file) && Files.readAllBytes(file).lastOrNull()?.let { it != '\n'.code.toByte() } == true
            val separator = if (unterminated) "\n" else ""
            Files.writeString(file, "$separator$normalized\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            // 다음에 읽지 못해도 방금 등록한 주소를 거부하지 않게 한다.
            lastRead = lastRead.orEmpty() + normalized
            log.info("접속 클라이언트 주소 등록: {}", normalized)
        }
        return true
    }
}

/**
 * 로그인에 성공한 주소를 등록한다. 접속만으로 등록하면 아무나 들어와 자리를 채울 수 있다.
 * 주소는 `remoteAddr`만 쓴다 — `X-Forwarded-For`는 보내는 쪽이 바꿀 수 있다.
 */
class ClientRegistrationStrategy(
    private val registry: ClientRegistry,
    private val licenseService: LicenseService,
) : SessionAuthenticationStrategy {
    override fun onAuthentication(authentication: Authentication, request: HttpServletRequest, response: HttpServletResponse) {
        if (!registry.register(request.remoteAddr)) throw ClientLimitExceededException(licenseService.status().maxClients)
    }
}

/**
 * 등록되지 않았고 등록할 자리도 없는 주소의 요청을 막는다. 로그인을 요구하지 않는 설정에서는
 * 등록할 로그인 시점이 없어 접속하는 즉시 등록한다([registerOnConnect]).
 * 로그인한 세션이 다른 주소로 옮긴 경우(DHCP, 유·무선 전환)도 다시 로그인하지 않으므로 여기서 등록한다.
 */
class ClientAddressFilter(
    private val registry: ClientRegistry,
    private val registerOnConnect: Boolean,
) : OncePerRequestFilter() {

    // 로드밸런서·감시 도구의 상태 점검은 클라이언트가 아니다.
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.requestURI.removePrefix(request.contextPath).startsWith("/actuator/health")

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain) {
        val address = request.remoteAddr
        val allowed = if (registerOnConnect || signedIn(request)) registry.register(address) else registry.canConnect(address)
        if (allowed) return filterChain.doFilter(request, response)
        response.status = HttpServletResponse.SC_FORBIDDEN
        response.contentType = "text/plain;charset=UTF-8"
        response.writer.write("등록되지 않은 클라이언트 주소($address)입니다. 관리자에게 등록 또는 라이선스 갱신을 요청하세요.")
    }

    // 이 필터는 SecurityContextHolder가 채워지기 전에 돌아 세션을 직접 본다.
    private fun signedIn(request: HttpServletRequest): Boolean =
        request.getSession(false)?.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) != null
}
