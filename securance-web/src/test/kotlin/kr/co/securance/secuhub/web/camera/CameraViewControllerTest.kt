package kr.co.securance.secuhub.web.camera

import kr.co.securance.secuhub.web.gate.CameraAddressService
import kr.co.securance.secuhub.web.gate.CameraRow
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScope
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.WriteListener
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.session.SessionRegistry
import org.springframework.security.core.session.SessionRegistryImpl
import org.springframework.ui.ExtendedModelMap
import org.springframework.web.server.ResponseStatusException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class CameraViewControllerTest {
    private val rows = listOf(
        CameraRow("group", 10, "내 그룹", "rtsp://u:pw@10.0.0.1/live", locId = 1, grpId = 10),
        CameraRow("gate", 11, "주소 없는 게이트", "", locId = 1, grpId = 10),
        CameraRow("group", 20, "다른 그룹", "rtsp://10.0.0.2/live", locId = 2, grpId = 20),
    )
    private val addresses = mock(CameraAddressService::class.java).also { `when`(it.list()).thenReturn(rows) }
    private val gates = mock(CameraGateService::class.java).also {
        `when`(it.gates("group", 10)).thenReturn(listOf(CameraGate("1번", "10.1.0.1", 1, 2, locId = 1, grpId = 10)))
    }
    private var launched = 0
    private val relay = CameraRelay(CameraRelaySettings()) {
        launched++
        FakeProcess("frame".toByteArray())
    }
    private var sessions = SessionRegistryImpl()
    private fun controllerWith(relay: CameraRelay, sessions: SessionRegistry) = CameraViewController(
        addresses,
        gates,
        relay,
        mock(MenuProvider::class.java),
        scopeProviderOf(AccessScope(setOf(1L), null)),
        sessions,
        keepAliveIdleMinutes = 0,
    )
    private val controller = controllerWith(relay, sessions)
    private val viewer = TestingAuthenticationToken("v", "", "ROLE_VIEW")
    private val operator = TestingAuthenticationToken("c", "", "ROLE_VIEW", "ROLE_CONTROL")

    @Test
    fun `목록에는 범위 안의 주소 있는 카메라만 주소 없이 보인다`() {
        val model = ExtendedModelMap()
        controller.list(model)

        assertEquals(listOf(CameraLink("group", 10, "내 그룹")), model.getAttribute("cameras"))
    }

    @Test
    fun `목록은 위치 ID, 그룹 ID, 대상 ID 순이다`() {
        `when`(addresses.list()).thenReturn(
            listOf(
                CameraRow("group", 12, "가", "rtsp://10.0.0.1/a", locId = 1, grpId = 12),
                CameraRow("group", 10, "나", "rtsp://10.0.0.1/b", locId = 1, grpId = 10),
            ),
        )
        val model = ExtendedModelMap().also { controller.list(it) }

        assertEquals(listOf(10L, 12L), (model.getAttribute("cameras") as List<*>).map { (it as CameraLink).id })
    }

    // ffmpeg의 오류 출력은 주소가 섞여 버리므로, 어느 카메라가 실패했는지는 서버가 남겨야 한다.
    @Test
    fun `영상을 열지 못하면 대상은 로그에 남기고 주소는 남기지 않는다`(output: CapturedOutput) {
        val failing = controllerWith(CameraRelay(CameraRelaySettings()) { FakeProcess(ByteArray(0)) }, sessions)

        failing.stream("group", 10, MockHttpServletRequest(), MockHttpServletResponse())

        assertTrue("group 10" in output.all)
        assertFalse("10.0.0.1" in output.all)
    }

    // HEAD는 본문을 버려 시청자가 떠난 것을 알 수 없다. 영상을 열면 자리가 계속 잠긴다.
    @Test
    fun `HEAD 요청에는 ffmpeg를 띄우지 않는다`() {
        controller.stream("group", 10, MockHttpServletRequest("HEAD", "/cameras/group/10/stream"), MockHttpServletResponse())

        assertEquals(0, launched)
    }

    @Test
    fun `게이트 제어 대상은 제어 권한이 있을 때만 화면에 싣는다`() {
        val viewerModel = ExtendedModelMap().also { controller.view("group", 10, viewer, it) }
        val operatorModel = ExtendedModelMap().also { controller.view("group", 10, operator, it) }

        assertEquals(emptyList<CameraGate>(), viewerModel.getAttribute("gates"))
        assertEquals(1, (operatorModel.getAttribute("gates") as List<*>).size)
        assertFalse(viewerModel.asMap().values.any { it.toString().contains("pw@") })
    }

    @Test
    fun `관리자 권한만 있으면 카메라는 보지만 제어 대상은 싣지 않는다`() {
        val admin = TestingAuthenticationToken("a", "", "ROLE_ADMIN")
        val model = ExtendedModelMap().also { controller.view("group", 10, admin, it) }

        assertEquals(emptyList<CameraGate>(), model.getAttribute("gates"))
    }

    @Test
    fun `범위 밖 카메라는 화면도 영상도 없다`() {
        assertFailsWith<ResponseStatusException> { controller.view("group", 20, viewer, ExtendedModelMap()) }
        val response = MockHttpServletResponse()

        controller.stream("group", 20, MockHttpServletRequest(), response)

        assertEquals(404, response.status)
        assertEquals(0, launched)
    }

    @Test
    fun `영상은 multipart로 내보낸다`() {
        val response = MockHttpServletResponse()

        controller.stream("group", 10, MockHttpServletRequest(), response)

        assertEquals("multipart/x-mixed-replace;boundary=ffmpeg", response.contentType)
        assertEquals("frame", response.contentAsString)
        assertTrue(response.getHeader("Cache-Control")!!.contains("no-store"))
    }

    @Test
    fun `로그인한 사용자 몫을 다 쓰면 영상을 열지 않는다`() {
        val limited = CameraRelay(CameraRelaySettings(maxStreamsPerUser = 1)) { FakeProcess("frame".toByteArray()) }
        limited.open("rtsp://10.0.0.1/live", "kim").use {
            val request = MockHttpServletRequest().apply { userPrincipal = TestingAuthenticationToken("kim", "") }
            sessions.registerNewSession(request.getSession(true)!!.id, "kim")
            val response = MockHttpServletResponse()

            controllerWith(limited, sessions).stream("group", 10, request, response)

            assertEquals(503, response.status)
        }
    }

    /** [whileStreaming]은 첫 영상을 내보낸 직후 실행된다 — 시청 중에 생기는 일을 흉내 낸다. */
    private fun watch(whileStreaming: (String) -> Unit): String {
        val sessions = SessionRegistryImpl()
        val request = MockHttpServletRequest()
        val sessionId = request.getSession(true)!!.id
        sessions.registerNewSession(sessionId, "v")
        val response = object : MockHttpServletResponse() {
            private var first = true
            override fun getOutputStream(): ServletOutputStream {
                val target = super.getOutputStream()
                return object : ServletOutputStream() {
                    override fun isReady() = true
                    override fun setWriteListener(listener: WriteListener) = Unit
                    override fun write(b: Int) = target.write(b)
                    override fun flush() {
                        if (first) whileStreaming(sessionId).also { first = false }
                    }
                }
            }
        }
        val twoChunks = CameraRelay(CameraRelaySettings()) { FakeProcess(ByteArray(20 * 1024) { 'a'.code.toByte() }) }
        controllerWith(twoChunks, sessions).also { this.sessions = sessions }.stream("group", 10, request, response)
        return response.contentAsString
    }

    @Test
    fun `로그인이 유지되면 끝까지 보낸다`() {
        assertEquals(20 * 1024, watch {}.length)
    }

    @Test
    fun `다른 곳의 로그인에 밀려나면 영상을 끊는다`() {
        val sent = watch { sessions.getSessionInformation(it)!!.expireNow() }

        assertEquals(16 * 1024, sent.length)
    }

    @Test
    fun `로그아웃하거나 세션이 만료되면 영상을 끊는다`() {
        val sent = watch { sessions.removeSessionInformation(it) }

        assertEquals(16 * 1024, sent.length)
    }

    // 영상을 여는 데 수십 초가 걸릴 수 있다. 그사이 로그아웃하면 "레지스트리에 없음"을 통과로 보면 안 된다.
    @Test
    fun `영상을 여는 동안 로그인이 끝나면 아무것도 보내지 않는다`() {
        val request = MockHttpServletRequest().apply { userPrincipal = viewer }
        val sessionId = request.getSession(true)!!.id
        sessions.registerNewSession(sessionId, "v")
        val slow = CameraRelay(CameraRelaySettings()) {
            sessions.removeSessionInformation(sessionId)
            FakeProcess("frame".toByteArray())
        }
        val response = MockHttpServletResponse()

        controllerWith(slow, sessions).stream("group", 10, request, response)

        assertEquals("", response.contentAsString)
    }

    @Test
    fun `로그인이 이미 끝난 요청에는 ffmpeg를 띄우지 않는다`() {
        val request = MockHttpServletRequest().apply { userPrincipal = viewer }
        request.getSession(true)
        val response = MockHttpServletResponse()

        controller.stream("group", 10, request, response)

        assertEquals(401, response.status)
        assertEquals(0, launched)
    }

    @Test
    fun `주소가 없으면 ffmpeg를 띄우지 않는다`() {
        val response = MockHttpServletResponse()

        controller.stream("gate", 11, MockHttpServletRequest(), response)

        assertEquals(404, response.status)
        assertEquals(0, launched)
    }
}
