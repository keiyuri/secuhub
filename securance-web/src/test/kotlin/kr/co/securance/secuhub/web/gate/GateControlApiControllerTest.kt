package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import kr.co.securance.secuhub.server.control.GateControlRequest
import kr.co.securance.secuhub.server.control.GateControlResult
import kr.co.securance.secuhub.server.control.GateControlService as ServerGateControlService
import kr.co.securance.secuhub.server.control.GateFaultResolutionService
import kr.co.securance.secuhub.web.common.GateKey
import kr.co.securance.secuhub.web.common.WebConfig
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import kr.co.securance.secuhub.web.security.GateControlReauthService
import kr.co.securance.secuhub.web.security.SecuritySettingsProperties
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

// AccessReportControllerTest와 동일한 사정(securance-web에는 @SpringBootApplication이 없다) —
// @WebMvcTest가 기준으로 삼을 @SpringBootConfiguration을 이 패키지에 최소로 하나 둔다.
// AuthenticationPrincipalArgumentResolver를 직접 등록한다 — 이 리졸버가 없으면 @AuthenticationPrincipal
// 파라미터를 스프링이 @ModelAttribute로 오인해 "No primary or single unique constructor found for
// interface UserDetails"로 실패한다(실측). 등록을 담당하는 WebMvcSecurityConfiguration은
// spring-security-config 내부에서 package-private이라 직접 Import할 수 없어, 리졸버만 수동으로 단다.
@SpringBootConfiguration
@EnableAutoConfiguration
private class TestGateControlWebApp : WebMvcConfigurer {
    override fun addArgumentResolvers(resolvers: MutableList<HandlerMethodArgumentResolver>) {
        resolvers.add(AuthenticationPrincipalArgumentResolver())
    }
}

/**
 * [GateControlApiController] HTTP 레벨 검증 — 2026-08-13 Opus 전체 리뷰 지적(제어 명령 API처럼
 * 결과에 따라 HTTP 상태를 4가지로 분기하는 컨트롤러에 MockMvc 테스트가 없었다). [GateControlResult]
 * 각 값이 실제로 의도한 HTTP 상태로 매핑되는지, 그리고 리셋 엔드포인트의 "명령이 실제로
 * SENT되었을 때만 장애를 해제한다"는 계약을 검증한다.
 */
@WebMvcTest(GateControlApiController::class)
@Import(GateControlApiController::class, WebConfig::class)
@EnableConfigurationProperties(SecuritySettingsProperties::class)
class GateControlApiControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var gateControlService: ServerGateControlService

    @MockitoBean
    private lateinit var faultResolutionService: GateFaultResolutionService

    @MockitoBean
    private lateinit var fireGuard: FireCommandGuard

    @MockitoBean
    private lateinit var lastModeGuard: LastModeGuard

    @MockitoBean
    private lateinit var reauthService: GateControlReauthService

    @MockitoBean
    private lateinit var scopeProvider: AccessScopeProvider

    // Mockito는 Set 반환값을 빈 집합으로 채우므로 "제한 없음"(null)을 명시한다.
    @BeforeEach
    fun unrestricted() {
        `when`(scopeProvider.allowedLanes()).thenReturn(null)
    }

    @Test
    @WithMockUser
    fun `발급하지 않은 게이트 키는 보내지 않고 400으로 응답한다`() {
        for (path in listOf("command" to "OPEN", "reset" to "RESET_MOTOR")) {
            mockMvc.post("/api/gate-control/${path.first}") {
                param("gateKey", "192.168.0.10")
                param("dtlLaneNo", "1")
                param("command", path.second)
                with(csrf())
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.result") { value("REJECTED") }
            }
        }
        Mockito.verifyNoInteractions(gateControlService)
    }

    @Test
    @WithMockUser
    fun `SENT 결과는 200으로 응답한다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.SENT)

        mockMvc.post("/api/gate-control/command") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "OPEN")
            with(csrf())
        }.andExpect {
            status { isOk() }
            jsonPath("$.result") { value("SENT") }
        }
    }

    @Test
    @WithMockUser
    fun `QUEUED 결과는 202로 응답한다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.QUEUED)

        mockMvc.post("/api/gate-control/command") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "OPEN")
            with(csrf())
        }.andExpect {
            status { isAccepted() }
            jsonPath("$.result") { value("QUEUED") }
        }
    }

    @Test
    @WithMockUser
    fun `NOT_CONNECTED 결과는 503으로 응답한다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.NOT_CONNECTED)

        mockMvc.post("/api/gate-control/command") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "OPEN")
            with(csrf())
        }.andExpect {
            status { isServiceUnavailable() }
        }
    }

    @Test
    @WithMockUser
    fun `일반 명령 경로로 온 리셋은 마지막 모드 확인을 거치지 않으므로 거부한다`() {
        for (command in SpeedGateControlCommand.entries.filter { it.isReset }) {
            mockMvc.post("/api/gate-control/command") {
                param("gateKey", GateKey.of("192.168.0.10"))
                param("dtlLaneNo", "1")
                param("command", command.name)
                with(csrf())
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.result") { value("REJECTED") }
            }
        }
        Mockito.verifyNoInteractions(gateControlService)
    }

    @Test
    @WithMockUser
    fun `화재 확인이 필요하면 409로 응답하고 전송하지 않는다`() {
        `when`(fireGuard.warning("CL", listOf("192.168.0.10" to 1))).thenReturn("화재 경고")

        mockMvc.post("/api/gate-control/command") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "CLOSE")
            with(csrf())
        }.andExpect {
            status { isConflict() }
            jsonPath("$.fireConfirmRequired") { value(true) }
        }
        Mockito.verifyNoInteractions(gateControlService)
    }

    private fun postReset(confirmMode: Boolean) = mockMvc.post("/api/gate-control/reset") {
        param("gateKey", GateKey.of("192.168.0.10"))
        param("dtlLaneNo", "1")
        param("command", "RESET_SYSTEM")
        if (confirmMode) param("confirmMode", "true")
        with(csrf())
    }

    @Test
    @WithMockUser
    fun `마지막 모드를 믿기 어려운 리셋은 확인받기 전에는 보내지 않는다`() {
        `when`(lastModeGuard.warning(listOf("192.168.0.10" to 1)))
            .thenReturn(LastModeGuard.Warning("모드 경고", listOf("192.168.0.10/1")))
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.QUEUED)

        postReset(confirmMode = false).andExpect {
            status { isConflict() }
            jsonPath("$.modeConfirmRequired") { value(true) }
            jsonPath("$.message") { value("모드 경고") }
        }
        Mockito.verifyNoInteractions(gateControlService)

        postReset(confirmMode = true).andExpect { status { isAccepted() } }
    }

    @Test
    @WithMockUser(roles = ["CONTROL"])
    fun `권한 범위 밖 레인은 모드 상태를 알려 주지 않고 거부한다`() {
        `when`(scopeProvider.allowedLanes()).thenReturn(setOf("192.168.0.99" to 1))
        postReset(confirmMode = false).andExpect { status { isForbidden() } }
        Mockito.verifyNoInteractions(lastModeGuard)
    }

    // 인터셉터가 게이트 명령 경로에 실제로 등록돼 있는지까지 확인한다.
    @Test
    @WithMockUser
    fun `자리를 비운 세션의 명령은 401이고 전송하지 않는다`() {
        val stale = org.springframework.mock.web.MockHttpSession()
        stale.setAttribute(
            kr.co.securance.secuhub.web.security.UserActivityTracker.LAST_INPUT_ATTRIBUTE,
            System.currentTimeMillis() - 31 * 60_000L,
        )

        mockMvc.post("/api/gate-control/command") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "OPEN")
            session = stale
            with(csrf())
        }.andExpect {
            status { isUnauthorized() }
            jsonPath("$.loginRequired") { value(true) }
        }
        Mockito.verifyNoInteractions(gateControlService)
    }

    @Test
    @WithMockUser
    fun `REJECTED 결과는 429로 응답한다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.REJECTED)

        mockMvc.post("/api/gate-control/command") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "OPEN")
            with(csrf())
        }.andExpect {
            status { isTooManyRequests() }
        }
    }

    @Test
    @WithMockUser
    fun `리셋이 아닌 명령으로 reset 엔드포인트를 호출하면 400과 REJECTED를 반환하고 장애 해제를 시도하지 않는다`() {
        mockMvc.post("/api/gate-control/reset") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "OPEN")
            with(csrf())
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.result") { value("REJECTED") }
        }

        Mockito.verifyNoInteractions(faultResolutionService)
    }

    @Test
    @WithMockUser
    fun `화재 비상 해제는 해제 건수를 담고 풀 것이 없으면 409로 알린다`() {
        `when`(faultResolutionService.clearFireEmergency("192.168.0.10", 1, "user")).thenReturn(2, 0)
        `when`(faultResolutionService.countOpenFireEmergency("192.168.0.10", 1)).thenReturn(3L)

        mockMvc.post("/api/gate-control/alarm-clear") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            with(csrf())
        }.andExpect {
            status { isOk() }
            jsonPath("$.resolvedFaults") { value(2) }
            // 옛 행만 풀리고 켜진 경보가 남으면 끝난 것으로 읽히지 않게 남은 건수를 알린다.
            jsonPath("$.message") { value("화재·비상 2건을 해제했습니다. 켜져 있거나 확인하지 않은 3건은 남아 있습니다.") }
        }
        mockMvc.post("/api/gate-control/alarm-clear") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            with(csrf())
        }.andExpect {
            status { isConflict() }
            jsonPath("$.result") { value("REJECTED") }
        }

        Mockito.verifyNoInteractions(gateControlService)
    }

    @Test
    @WithMockUser
    fun `리셋 명령이 SENT되면 장애 해제를 시도하고 해제 건수를 응답에 담는다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.SENT)
        `when`(
            faultResolutionService.resolveByResetCommand(
                dtlIp = "192.168.0.10",
                dtlLaneNo = 1,
                command = SpeedGateControlCommand.RESET_SYSTEM,
                resolvedBy = "user",
            ),
        ).thenReturn(3)

        mockMvc.post("/api/gate-control/reset") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "RESET_SYSTEM")
            with(csrf())
            with(user("user"))
        }.andExpect {
            status { isOk() }
            jsonPath("$.resolvedFaults") { value(3) }
        }
    }

    @Test
    @WithMockUser
    fun `리셋 명령이 QUEUED에 그치면(SENT 아님) 장애 해제를 시도하지 않는다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.QUEUED)

        mockMvc.post("/api/gate-control/reset") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "RESET_SYSTEM")
            with(csrf())
        }.andExpect {
            status { isAccepted() }
        }

        Mockito.verifyNoInteractions(faultResolutionService)
    }

    @Test
    @WithMockUser
    fun `장애 해제 도중 예외가 나도 리셋 응답 자체는 성공(SENT)으로 유지한다`() {
        `when`(gateControlService.send(anyRequest())).thenReturn(GateControlResult.SENT)
        `when`(
            faultResolutionService.resolveByResetCommand(
                anyKtString(), anyInt(), anyKtCommand(), anyKtString(),
            ),
        ).thenThrow(RuntimeException("DB 장애"))

        mockMvc.post("/api/gate-control/reset") {
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "RESET_SYSTEM")
            with(csrf())
        }.andExpect {
            status { isOk() }
            jsonPath("$.result") { value("SENT") }
            jsonPath("$.resolvedFaults") { value(0) }
        }
    }

    private fun anyRequest(): GateControlRequest = anyOf()

    @Test
    @WithMockUser(roles = ["CONTROL"])
    fun `권한 범위 밖 레인은 화재 여부를 알려 주지 않고 거부한다`() {
        `when`(scopeProvider.allowedLanes()).thenReturn(setOf("192.168.0.99" to 1))
        `when`(fireGuard.warning("CL", listOf("192.168.0.10" to 1))).thenReturn("화재 경고")

        mockMvc.post("/api/gate-control/command") {
            with(csrf())
            param("gateKey", GateKey.of("192.168.0.10"))
            param("dtlLaneNo", "1")
            param("command", "CLOSE")
        }.andExpect { status { isForbidden() } }
    }
}


private fun <T> anyOf(): T {
    Mockito.any<T>()
    @Suppress("UNCHECKED_CAST")
    return null as T
}
private fun anyKtString(): String = anyOf()
private fun anyKtCommand(): SpeedGateControlCommand = anyOf()
