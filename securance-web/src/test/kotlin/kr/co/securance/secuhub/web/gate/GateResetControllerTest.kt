package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.common.IpDisplayUtil
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * [GateResetController] HTTP 레벨 검증(2026-08-25 소스 전수 검토 지적 — 내부 서비스
 * [GateResetGridService]는 `GateResetGridServiceTest`로 커버되지만, 라우팅/리다이렉트/플래시
 * 메시지 분기를 잇는 이 컨트롤러 자체는 어떤 테스트에서도 인스턴스화된 적이 없었다).
 *
 * 같은 `web.gate` 패키지에 이미 `GateControlApiControllerTest`가 `@SpringBootConfiguration`
 * 최소 설정(`TestGateControlWebApp`)을 두고 있다 — `@WebMvcTest`는 패키지 기준으로 위로 올라가며
 * 찾으므로 여기서 별도로 선언하지 않는다(`GateFieldsErrorsRenderingTest`와 동일한 이유,
 * 중복 선언 시 "Found multiple @SpringBootConfiguration" 충돌).
 */
@WebMvcTest(GateResetController::class)
@Import(GateResetController::class, IpDisplayUtil::class)
class GateResetControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var gateResetGridService: GateResetGridService

    @MockitoBean
    private lateinit var locationService: GateLocationService

    @MockitoBean
    private lateinit var groupService: GateGroupService

    @MockitoBean
    private lateinit var gateControlService: GateControlService

    @MockitoBean
    private lateinit var menuProvider: MenuProvider

    @MockitoBean
    private lateinit var lastModeGuard: LastModeGuard

    private fun detail(id: Long) = kr.co.securance.secuhub.domain.entity.GateLocation(locId = 1L, locName = "본관").let { location ->
        kr.co.securance.secuhub.domain.entity.GateDetail(
            dtlId = id, location = location,
            group = kr.co.securance.secuhub.domain.entity.GateGroup(grpId = 2L, location = location, grpName = "1층"),
            dtlIp = "192.168.0.1$id", dtlLaneNo = 1, dtlType = 1,
        )
    }

    @Test
    @WithMockUser
    fun `모드 확인이 필요하면 아무 레인도 리셋하지 않고, 확인하면 보낸다`() {
        val lanes = listOf("192.168.0.11" to 1, "192.168.0.12" to 1)
        val warning = LastModeGuard.Warning("모드 경고", listOf("192.168.0.12/1"))
        `when`(gateResetGridService.filterByGroupMembership(eq(2L), anyList())).thenReturn(listOf(1L, 2L))
        `when`(gateControlService.findDetailOrNull(1L)).thenReturn(detail(1L))
        `when`(gateControlService.findDetailOrNull(2L)).thenReturn(detail(2L))
        `when`(gateControlService.sendReset(anyLong(), anyString())).thenReturn(true)
        `when`(lastModeGuard.warning(lanes, emptyList())).thenReturn(warning)

        mockMvc.post("/gates/reset/execute") {
            param("grpId", "2")
            param("dtlIds", "1", "2")
            with(csrf())
        }.andExpect {
            status { is3xxRedirection() }
            flash { attribute("modeWarning", warning) }
            flash { attribute("checkedDtlIds", listOf(1L, 2L)) }
        }
        verify(gateControlService, never()).sendReset(anyLong(), anyString())

        mockMvc.post("/gates/reset/execute") {
            param("grpId", "2")
            param("dtlIds", "1", "2")
            param("confirmMode", "192.168.0.12/1")
            with(csrf())
        }.andExpect { flash { attributeExists("message") } }
        verify(lastModeGuard).warning(lanes, listOf("192.168.0.12/1"))
    }

    @Test
    @WithMockUser
    fun `되돌아온 화면은 경고와 확인란을 보여 주고 선택을 유지한다`() {
        `when`(gateResetGridService.rowsFor(2L)).thenReturn(
            listOf(GateResetRow(1L, 1, "192.168.0.11", "1번", true), GateResetRow(2L, 1, "192.168.0.12", "2번", true)),
        )
        val html = mockMvc.get("/gates/reset") {
            param("grpId", "2")
            flashAttr("modeWarning", LastModeGuard.Warning("모드 경고", listOf("192.168.0.12/1", "192.168.0.13/1")))
            flashAttr("checkedDtlIds", listOf(2L))
            with(csrf())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString

        assert(html.contains("모드 경고"))
        assert(html.contains("*.*.0.11") && !html.contains("192.168.0.11")) { "그리드는 가린 IP만 보여 준다" }
        assert(html.contains("name=\"confirmMode\" value=\"192.168.0.12/1,192.168.0.13/1\""))
        val checked = Regex("<input[^>]*class=\"reset-row\"[^>]*>").findAll(html).map { it.value.contains("checked") }.toList()
        assert(checked == listOf(false, true)) { "선택 상태: $checked" }
    }

    @Test
    @WithMockUser
    fun `그룹을 지정해 조회하면 그리드 행을 모델에 담는다`() {
        `when`(menuProvider.menu()).thenReturn(emptyList())
        `when`(locationService.findAllActive()).thenReturn(emptyList())
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(listOf(group(2L, "1층")))
        `when`(gateResetGridService.rowsFor(2L)).thenReturn(
            listOf(GateResetRow(dtlId = 1L, dtlLaneNo = 1, dtlIp = "192.168.0.10", dtlName = "1번", online = true)),
        )

        mockMvc.get("/gates/reset") {
            param("locId", "1")
            param("grpId", "2")
            with(csrf())
        }.andExpect {
            status { isOk() }
            model { attribute("rows", listOf(GateResetRow(1L, 1, "192.168.0.10", "1번", true))) }
        }
    }

    private fun group(id: Long, name: String) =
        kr.co.securance.secuhub.domain.entity.GateGroup(grpId = id, location = kr.co.securance.secuhub.domain.entity.GateLocation(locId = 1L, locName = "본관"), grpName = name)

    @Test
    @WithMockUser
    fun `위치만 고르면 하위 그룹 전체의 레인을 그룹명과 함께 보여 준다`() {
        val groups = listOf(group(2L, "1층"), group(3L, "2층"))
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(groups)
        `when`(gateResetGridService.rowsFor(2L)).thenReturn(listOf(GateResetRow(1L, 1, "192.168.0.11", "1번", true)))
        `when`(gateResetGridService.rowsFor(3L)).thenReturn(listOf(GateResetRow(2L, 1, "192.168.0.12", "2번", true)))

        mockMvc.get("/gates/reset") {
            param("locId", "1")
            // 위치를 바꾸면 이전 위치의 그룹이 함께 넘어온다. 하위가 아니면 버린다.
            param("grpId", "99")
            with(csrf())
        }.andExpect {
            status { isOk() }
            model {
                attribute("rows", listOf(GateResetRow(1L, 1, "192.168.0.11", "1번", true, "1층"), GateResetRow(2L, 1, "192.168.0.12", "2번", true, "2층")))
            }
        }
    }

    @Test
    @WithMockUser
    fun `위치 전체 조회는 조회 전용이고 그룹을 고르지 않은 리셋은 보내지 않는다`() {
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(listOf(group(2L, "1층")))
        `when`(gateResetGridService.rowsFor(2L)).thenReturn(listOf(GateResetRow(1L, 1, "192.168.0.11", "1번", true)))

        val html = mockMvc.get("/gates/reset") {
            param("locId", "1")
            with(csrf())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assert(html.contains("1번") && !html.contains("name=\"dtlIds\"") && !html.contains("선택 리셋 실행")) { "위치 전체에서는 고를 수 없어야 한다" }

        mockMvc.post("/gates/reset/execute") {
            param("locId", "1")
            param("dtlIds", "1")
            with(csrf())
        }.andExpect { status { is3xxRedirection() } }
        verify(gateControlService, never()).sendReset(anyLong(), anyString())
    }

    @Test
    @WithMockUser
    fun `그룹이 없는 위치로 바꾸면 이전 위치의 그룹을 남기지 않는다`() {
        `when`(groupService.findAllActiveByLocation(5L)).thenReturn(emptyList())
        `when`(gateResetGridService.rowsFor(2L)).thenReturn(listOf(GateResetRow(1L, 1, "192.168.0.11", "1번", true)))

        val html = mockMvc.get("/gates/reset") {
            param("locId", "5")
            param("grpId", "2")
            with(csrf())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assert(!html.contains("name=\"dtlIds\"")) { "다른 위치의 게이트를 고를 수 있으면 안 된다" }
        verify(gateResetGridService, never()).rowsFor(2L)
    }

    @Test
    @WithMockUser
    fun `선택한 게이트가 없으면 리셋을 실행하지 않고 안내 메시지만 남긴다`() {
        mockMvc.post("/gates/reset/execute") {
            param("locId", "1")
            param("grpId", "2")
            with(csrf())
        }.andExpect {
            status { is3xxRedirection() }
            redirectedUrl("/gates/reset?locId=1&grpId=2")
            flash { attributeExists("error") }
        }
    }

    @Test
    @WithMockUser
    fun `선택한 그룹에 속하지 않는 게이트는 거부되고 나머지만 리셋된다`() {
        // 요청은 dtlId 1,2를 담았지만 실제로 grpId에 속한 것은 1뿐인 상황(교차 검증 우회 시도).
        `when`(gateResetGridService.filterByGroupMembership(eq(2L), anyList())).thenReturn(listOf(1L))
        `when`(gateControlService.sendReset(eq(1L), anyString())).thenReturn(true)

        val result = mockMvc.post("/gates/reset/execute") {
            param("locId", "1")
            param("grpId", "2")
            param("dtlIds", "1", "2")
            with(csrf())
        }.andExpect {
            status { is3xxRedirection() }
            flash { attributeExists("error") }
        }.andReturn()

        val message = result.flashMap["error"] as String
        assert(message.contains("거부")) { "거부된 dtlId 안내가 메시지에 없다: $message" }

        // 메시지 문자열만으로는 컨트롤러가 실제로 dtlId=2를 걸러냈는지 증명하지 못한다 — 예를 들어
        // sendReset에 filterByGroupMembership 결과(targets) 대신 원본 요청(requested)을 그대로
        // 넘기는 회귀가 들어와도 rejected 계산 자체는 별개로 이뤄지므로 메시지에는 여전히 "거부"가
        // 남는다. 2026-08-20 Codex 적대적 리뷰가 지적했던 교차그룹 우회 구멍의 재발을 실제로
        // 막으려면 거부된 dtlId에 대해 sendReset이 호출되지 않았음을 직접 검증해야 한다.
        verify(gateControlService, never()).sendReset(eq(2L), anyString())
    }

    @Test
    @WithMockUser
    fun `리셋 명령 전송에 실패하면 실패 건수를 메시지에 남긴다`() {
        `when`(gateResetGridService.filterByGroupMembership(eq(2L), anyList())).thenReturn(listOf(1L))
        `when`(gateControlService.sendReset(eq(1L), anyString())).thenReturn(false)

        val result = mockMvc.post("/gates/reset/execute") {
            param("locId", "1")
            param("grpId", "2")
            param("dtlIds", "1")
            with(csrf())
        }.andExpect {
            status { is3xxRedirection() }
            flash { attributeExists("error") }
        }.andReturn()

        val message = result.flashMap["error"] as String
        assert(message.contains("실패")) { "실패 건수 안내가 메시지에 없다: $message" }
    }

    @Test
    @WithMockUser
    fun `전량 성공하면 성공 메시지를 남긴다`() {
        `when`(gateResetGridService.filterByGroupMembership(eq(2L), anyList())).thenReturn(listOf(1L, 2L))
        `when`(gateControlService.sendReset(anyLong(), anyString())).thenReturn(true)

        val result = mockMvc.post("/gates/reset/execute") {
            param("locId", "1")
            param("grpId", "2")
            param("dtlIds", "1", "2")
            with(csrf())
        }.andExpect {
            status { is3xxRedirection() }
            flash { attributeExists("message") }
        }.andReturn()

        assert(!result.flashMap.containsKey("error")) { "성공 케이스인데 error 플래시가 함께 남았다: ${result.flashMap}" }
    }
}
