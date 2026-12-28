package kr.co.securance.secuhub.web.camera

import kr.co.securance.secuhub.web.gate.CameraAddressService
import kr.co.securance.secuhub.web.gate.CameraRow
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScope
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import kr.co.securance.secuhub.web.common.GateKey
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.session.SessionRegistry
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

// 이 패키지에 최소 설정이 없으면 루트의 TestJpaApplication이 잡혀 모듈 전체를 스캔한다.
@SpringBootConfiguration
@EnableAutoConfiguration
private class TestCameraWebApp

@WebMvcTest(CameraViewController::class)
@Import(CameraViewController::class)
class CameraViewRenderingTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var addressService: CameraAddressService

    @MockitoBean
    private lateinit var gateService: CameraGateService

    @MockitoBean
    private lateinit var relay: CameraRelay

    @MockitoBean
    private lateinit var menuProvider: MenuProvider

    @MockitoBean
    private lateinit var scopeProvider: AccessScopeProvider

    @MockitoBean
    private lateinit var sessionRegistry: SessionRegistry

    private fun stub() {
        `when`(scopeProvider.current()).thenReturn(AccessScope.UNRESTRICTED)
        `when`(menuProvider.menu()).thenReturn(emptyList())
        `when`(addressService.list()).thenReturn(listOf(CameraRow("group", 10, "로비", "rtsp://u:secret@10.0.0.1/live", 1, 10)))
        `when`(gateService.gates("group", 10)).thenReturn(
            listOf(CameraGate("1번", "10.1.0.1", 1, 2), CameraGate("2번", "10.1.0.1", 2, 1)),
        )
    }

    @Test
    @WithMockUser(roles = ["VIEW", "CONTROL"])
    fun `영상 화면에는 중계 경로와 제어 버튼이 있고 카메라 주소는 없다`() {
        stub()

        // 이 슬라이스에는 보안 필터가 없어 컨트롤러가 받는 Authentication은 principal로 넣는다.
        mockMvc.get("/cameras/group/10") {
            with(csrf())
            principal = TestingAuthenticationToken("c", "", "ROLE_VIEW", "ROLE_CONTROL")
        }.andExpect {
            status { isOk() }
            content {
                string(
                    allOf(
                        containsString("data-stream-url=\"/cameras/group/10/stream\""),
                        containsString("data-keepalive-url=\"/cameras/keepalive\""),
                        containsString("data-keepalive-idle-minutes=\"0\""),
                        containsString("data-gate-key=\"${GateKey.of("10.1.0.1")}\""),
                        not(containsString("10.1.0.1")),
                        containsString("data-reverse=\"true\""),
                        containsString("전체 (2대)"),
                        containsString("/js/camera-view.js"),
                        // 바닥글 자리를 바꾸지 않는 화면에는 공통 바닥글이 그대로 남는다.
                        containsString("app-footer fs-7"),
                        not(containsString("secret")),
                    ),
                )
            }
        }
    }

    @Test
    @WithMockUser(roles = ["VIEW"])
    fun `세션 유지 요청은 내용 없이 응답한다`() {
        stub()

        mockMvc.get("/cameras/keepalive") { with(csrf()) }.andExpect { status { isNoContent() } }
    }

    @Test
    @WithMockUser(roles = ["VIEW"])
    fun `조회 권한만 있으면 제어 영역이 없다`() {
        stub()

        mockMvc.get("/cameras/group/10") { with(csrf()) }.andExpect {
            status { isOk() }
            content { string(allOf(not(containsString("camera-controls")), not(containsString("10.1.0.1")))) }
        }
    }

    @Test
    @WithMockUser(roles = ["VIEW"])
    fun `목록은 이름만 보여 주고 없는 대상은 404다`() {
        stub()

        mockMvc.get("/cameras") { with(csrf()) }.andExpect {
            status { isOk() }
            content { string(allOf(containsString("/cameras/group/10"), not(containsString("secret")))) }
        }
        mockMvc.get("/cameras/gate/999") { with(csrf()) }.andExpect { status { isNotFound() } }
    }
}
