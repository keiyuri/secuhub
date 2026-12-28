package kr.co.securance.secuhub.web.license

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ClientAddressFilterTest {

    @TempDir
    lateinit var dir: Path

    private val registry by lazy {
        ClientRegistry(dir.resolve("clients.ctlg"), LicenseService(dir.resolve("license.lic"), null))
    }

    private fun send(ip: String, registerOnConnect: Boolean = false, path: String = "/dashboard"):
        Pair<MockHttpServletResponse, MockFilterChain> {
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        val request = MockHttpServletRequest("GET", path).apply { remoteAddr = ip }
        ClientAddressFilter(registry, registerOnConnect).doFilter(request, response, chain)
        return response to chain
    }

    private fun fill() = (1..5).forEach { registry.register("10.0.0.$it") }

    @Test
    fun `자리가 없으면 등록되지 않은 주소를 403으로 막는다`() {
        fill()

        val (response, chain) = send("10.0.0.9")

        assertEquals(403, response.status)
        assertNull(chain.request)
    }

    @Test
    fun `등록한 주소와 상태 점검 요청은 통과한다`() {
        fill()

        assertNotNull(send("10.0.0.1").second.request)
        assertNotNull(send("10.0.0.9", path = "/actuator/health").second.request)
    }

    @Test
    fun `로그인이 필요 없는 설정에서만 접속하는 즉시 등록한다`() {
        send("10.0.0.1")
        assertEquals(emptyList(), registry.registered())

        send("10.0.0.1", registerOnConnect = true)
        assertEquals(listOf("10.0.0.1"), registry.registered())
    }

    @Test
    fun `로그인한 세션이 다른 주소로 옮기면 그 주소를 등록한다`() {
        val request = MockHttpServletRequest("GET", "/dashboard").apply {
            remoteAddr = "10.0.0.2"
            session!!.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, Any())
        }

        ClientAddressFilter(registry, registerOnConnect = false).doFilter(request, MockHttpServletResponse(), MockFilterChain())

        assertEquals(listOf("10.0.0.2"), registry.registered())
    }
}
