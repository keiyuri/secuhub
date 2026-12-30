package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.web.common.DisplayFormatUtil
import kr.co.securance.secuhub.web.common.ExcelExportService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import jakarta.servlet.http.HttpServletResponse
import kr.co.securance.secuhub.domain.entity.OprStatus
import kr.co.securance.secuhub.domain.entity.OprStatusId
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.LocalDate

// securance-web 모듈에는 @SpringBootApplication 메인 클래스가 없다(SecurityConfigTest와 동일한
// 사정 — 그건 securance-app에 있다). @WebMvcTest는 테스트 클래스 패키지 기준으로 위로 올라가며
// @SpringBootConfiguration을 찾으므로, 이 패키지(report) 안에 최소 설정을 하나 둔다.
@SpringBootConfiguration
@EnableAutoConfiguration
private class TestReportWebApp

/**
 * [AccessReportController] HTTP 레벨 검증(2026-08-13 코드 리뷰 지적 — `securance-web` 컨트롤러
 * 계층에 MockMvc 테스트가 전무했다). 서비스 단위 테스트로는 URL 매핑 실수나 인가 규칙과 실제
 * 라우팅의 불일치를 잡을 수 없어, 대표 사례로 이 컨트롤러에 HTTP 레벨 커버리지를 추가한다.
 *
 * 시큐리티 필터(로그인/역할 검증) 자체는 [SecurityConfigTest] 등에서 이미 충분히 커버되므로
 * 여기서는 실제 `SecurityConfig`를 갖다 쓰지 않는다. 대신 `dashboard-layout` 템플릿이 항상
 * `_csrf.token`을 참조하므로(thymeleaf-extras-springsecurity6), 실제 `CsrfFilter` 없이도
 * spring-security-test의 `csrf()` 요청 후처리기로 `_csrf` 요청 속성만 채워 렌더링이 깨지지
 * 않게 한다.
 */
// TestReportWebApp이 @SpringBootApplication이 아니라 @EnableAutoConfiguration뿐이라
// @AutoConfigurationPackage가 없다 — 그래서 @WebMvcTest(AccessReportController::class)만으로는
// 컨트롤러를 스캔할 기준 패키지가 없어 빈이 전혀 등록되지 않았다(실제로 겪은 실패: 요청이
// AccessReportController가 아니라 정적 리소스 핸들러로 떨어져 404가 났다). 컨트롤러 빈을
// 명시적으로 @Import해 스캔에 의존하지 않게 한다.
@WebMvcTest(AccessReportController::class)
@Import(AccessReportController::class, DisplayFormatUtil::class)
class AccessReportControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var accessReportService: AccessReportService

    @MockitoBean
    private lateinit var locationService: GateLocationService

    @MockitoBean
    private lateinit var groupService: GateGroupService

    @MockitoBean
    private lateinit var excelExportService: ExcelExportService

    // 사이드바(fragments/sidebar.html)는 MenuNode 판별 유니온을 SpringEL instanceof(T(...))로
    // 재귀 렌더링하는데, 이 컨트롤러 슬라이스 테스트에서는 그 재귀 렌더링 자체가 검증 대상이
    // 아니다 — 빈 메뉴로 대체해 이 테스트의 관심사(라우팅/모델/기간 상한)만 남긴다.
    @MockitoBean
    private lateinit var menuProvider: MenuProvider

    private val emptyResult = AccessReportResult(
        rows = Page.empty<kr.co.securance.secuhub.domain.entity.OprStatus>(PageRequest.of(0, AccessReportService.PAGE_SIZE)),
        totalIn = 0,
        totalOut = 0,
        totalDoor = 0,
    )

    @Test
    @WithMockUser
    fun `위치 그룹 파라미터 없이 조회하면 화면만 렌더링되고 서비스는 호출되지 않는다`() {
        `when`(menuProvider.menu()).thenReturn(emptyList())
        `when`(locationService.findAllActive()).thenReturn(emptyList())
        `when`(groupService.findAllActiveByLocation(null)).thenReturn(emptyList())

        mockMvc.get("/reports/access") { with(csrf()) }.andExpect {
            status { isOk() }
            model { attributeDoesNotExist("result") }
        }
    }

    @Test
    @WithMockUser
    fun `위치와 그룹을 지정하면 조회 결과를 모델에 담는다`() {
        `when`(menuProvider.menu()).thenReturn(emptyList())
        `when`(locationService.findAllActive()).thenReturn(emptyList())
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(listOf(group(2L)))
        `when`(accessReportService.search(anyLong(), anyLong(), anyLocalDate(), anyLocalDate(), anyInt()))
            .thenReturn(emptyResult)

        mockMvc.get("/reports/access") {
            param("locId", "1")
            param("grpId", "2")
            with(csrf())
        }.andExpect {
            status { isOk() }
            model { attributeExists("result") }
        }
    }

    @Test
    @WithMockUser
    fun `조회 기간이 3개월을 넘으면 상한으로 잘리고 안내 메시지가 뜬다`() {
        `when`(menuProvider.menu()).thenReturn(emptyList())
        `when`(locationService.findAllActive()).thenReturn(emptyList())
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(emptyList())
        `when`(accessReportService.search(anyLong(), anyLong(), anyLocalDate(), anyLocalDate(), anyInt()))
            .thenReturn(emptyResult)

        val from = LocalDate.now().minusYears(1).toString()
        val result = mockMvc.get("/reports/access") {
            param("locId", "1")
            param("grpId", "2")
            param("fromDate", from)
            with(csrf())
        }.andExpect {
            status { isOk() }
            model { attributeExists("error") }
        }.andReturn()

        val boundedFrom = result.modelAndView?.model?.get("fromDate") as LocalDate
        // AccessReportController.resolveRange는 3개월 상한을 넘는 fromDate를 to.minusMonths(3)으로
        // 잘라내야 한다 — 원래 요청한 1년 전 날짜가 그대로 쓰이면 안 된다.
        assert(boundedFrom.isAfter(LocalDate.parse(from))) { "3개월 상한이 적용되지 않았다: $boundedFrom" }
    }

    @Test
    @WithMockUser
    fun `엑셀 내보내기 결과가 상한 이내면 정상적으로 파일을 생성한다`() {
        val row = OprStatus(id = OprStatusId(oprDate = "20260828", oprSeq = 1, dtlIp = "10.0.0.1", dtlLaneNo = 1))
        val page = PageImpl(listOf(row), PageRequest.of(0, AccessReportService.MAX_EXPORT_ROWS), 1)
        `when`(accessReportService.searchForExport(anyLong(), anyLong(), anyLocalDate(), anyLocalDate()))
            .thenReturn(page)

        mockMvc.get("/reports/access/excel") {
            param("locId", "1")
            param("grpId", "2")
            with(csrf())
        }.andExpect {
            status { isOk() }
        }

        verify(excelExportService).export(
            response = anyOf<HttpServletResponse>(),
            fileName = anyOf<String>(),
            headers = anyOf<List<String>>(),
            rows = anyOf<List<List<Any?>>>(),
        )
    }

    @Test
    @WithMockUser
    fun `엑셀 내보내기 결과가 상한을 넘으면 잘라내지 않고 명시적으로 거부한다`() {
        // Codex 적대적 리뷰 지적(2026-08-28) 회귀 테스트 — 조회 결과가 MAX_EXPORT_ROWS를 넘으면
        // 오래된 행이 조용히 잘린 채로 "정상" 엑셀 파일이 내려가면 안 된다. totalElements만
        // 상한을 넘도록 구성해(content 자체는 페이지 크기 이내) 이 경로를 재현한다.
        val row = OprStatus(id = OprStatusId(oprDate = "20260828", oprSeq = 1, dtlIp = "10.0.0.1", dtlLaneNo = 1))
        val page = PageImpl(
            listOf(row),
            PageRequest.of(0, AccessReportService.MAX_EXPORT_ROWS),
            AccessReportService.MAX_EXPORT_ROWS + 1L,
        )
        `when`(accessReportService.searchForExport(anyLong(), anyLong(), anyLocalDate(), anyLocalDate()))
            .thenReturn(page)

        mockMvc.get("/reports/access/excel") {
            param("locId", "1")
            param("grpId", "2")
            with(csrf())
        }.andExpect {
            status { isEqualTo(413) } // SC_PAYLOAD_TOO_LARGE
        }

        verify(excelExportService, never()).export(
            response = anyOf<HttpServletResponse>(),
            fileName = anyOf<String>(),
            headers = anyOf<List<String>>(),
            rows = anyOf<List<List<Any?>>>(),
        )
    }

    @Test
    @WithMockUser
    fun `위치만 고르면 하위 그룹 전체를 조회한다`() {
        val location = kr.co.securance.secuhub.domain.entity.GateLocation(locId = 1L, locName = "본관")
        val today = LocalDate.now()
        `when`(groupService.findByLocation(1L)).thenReturn(
            listOf(
                kr.co.securance.secuhub.domain.entity.GateGroup(grpId = 2L, location = location, grpName = "1층"),
                kr.co.securance.secuhub.domain.entity.GateGroup(grpId = 3L, location = location, grpName = "2층"),
            ),
        )
        `when`(accessReportService.searchGroups(1L, listOf(2L, 3L), today, today, 0)).thenReturn(emptyResult)

        mockMvc.get("/reports/access") {
            param("locId", "1")
            param("grpId", "")
            param("fromDate", today.toString())
            param("toDate", today.toString())
            with(csrf())
        }.andExpect {
            status { isOk() }
            model { attributeExists("result") }
        }

        verify(accessReportService).searchGroups(1L, listOf(2L, 3L), today, today, 0)
    }

    @Test
    @WithMockUser
    fun `전체 조회는 사용 안 함 그룹의 과거 기록도 더하고 이름에 표시한다`() {
        val today = LocalDate.now()
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(listOf(group(2L)))
        `when`(groupService.findByLocation(1L)).thenReturn(listOf(group(2L), group(3L, useYn = false)))
        `when`(accessReportService.searchGroups(1L, listOf(2L, 3L), today, today, 0)).thenReturn(emptyResult)

        mockMvc.get("/reports/access") {
            param("locId", "1")
            param("fromDate", today.toString())
            param("toDate", today.toString())
            with(csrf())
        }.andExpect {
            status { isOk() }
            model { attribute("groupNames", mapOf(2L to "1층", 3L to "1층 (사용 안 함)")) }
            // 그룹 선택 목록에는 사용 중인 그룹만 남는다.
            model { attribute("allGroups", org.hamcrest.Matchers.hasSize<Any>(1)) }
        }
    }

    @Test
    @WithMockUser
    fun `전체 엑셀에도 사용 안 함 그룹을 표시해 담는다`() {
        val row = OprStatus(id = OprStatusId(oprDate = "20260828", oprSeq = 1, dtlIp = "10.0.0.1", dtlLaneNo = 1), grpId = 3L)
        `when`(groupService.findByLocation(1L)).thenReturn(listOf(group(3L, useYn = false)))
        `when`(accessReportService.searchGroupsForExport(eqOf(1L), eqOf(listOf(3L)), anyLocalDate(), anyLocalDate()))
            .thenReturn(PageImpl(listOf(row), PageRequest.of(0, AccessReportService.MAX_EXPORT_ROWS), 1))

        mockMvc.get("/reports/access/excel") {
            param("locId", "1")
            with(csrf())
        }.andExpect { status { isOk() } }

        val rows = Mockito.mockingDetails(excelExportService).invocations.single().arguments[3] as List<*>
        org.junit.jupiter.api.Assertions.assertEquals("1층 (사용 안 함)", (rows.single() as List<*>)[2])
    }

    @Test
    @WithMockUser
    fun `그룹이 없는 위치로 바꾸면 이전 위치의 그룹으로 조회하지 않는다`() {
        val today = LocalDate.now()
        `when`(groupService.findAllActiveByLocation(5L)).thenReturn(emptyList())
        `when`(accessReportService.searchGroups(5L, emptyList(), today, today, 0)).thenReturn(emptyResult)

        mockMvc.get("/reports/access") {
            param("locId", "5")
            param("grpId", "2")
            param("fromDate", today.toString())
            param("toDate", today.toString())
            with(csrf())
        }.andExpect { status { isOk() } }

        verify(accessReportService).searchGroups(5L, emptyList(), today, today, 0)
    }

    @Test
    @WithMockUser
    fun `음수 페이지는 첫 페이지로 조회한다`() {
        `when`(groupService.findAllActiveByLocation(1L)).thenReturn(listOf(group(2L)))
        val today = LocalDate.now()
        `when`(accessReportService.search(1L, 2L, today, today, 0)).thenReturn(emptyResult)

        mockMvc.get("/reports/access") {
            param("locId", "1")
            param("grpId", "2")
            param("fromDate", today.toString())
            param("toDate", today.toString())
            param("page", "-1")
            with(csrf())
        }.andExpect { status { isOk() } }

        verify(accessReportService).search(1L, 2L, today, today, 0)
    }
}

private fun group(id: Long, useYn: Boolean = true) = kr.co.securance.secuhub.domain.entity.GateGroup(
    grpId = id,
    location = kr.co.securance.secuhub.domain.entity.GateLocation(locId = 1L, locName = "본관"),
    grpName = "1층",
    useYn = useYn,
)

// Kotlin에서 Mockito의 Java any(Class)는 null을 반환하는데, Kotlin이 그 반환값을 비-nullable
// LocalDate로 취급해 즉시 null 체크 예외("any(...) must not be null")를 던진다 — 이 프로젝트는
// mockito-kotlin을 쓰지 않으므로, unchecked cast로 그 체크를 우회하는 표준 우회법을 쓴다.
// 반환 타입을 제네릭 T로 둬야 한다 — 구체 타입(LocalDate)에 대한 "as" 캐스트는 바이트코드에
// 실제 null 체크(CHECKCAST)를 남기지만, 소거되는 제네릭 T에 대한 캐스트는 Object 기준이라
// null이 그대로 통과한다.
private fun <T> anyOf(): T {
    Mockito.any<T>()
    @Suppress("UNCHECKED_CAST")
    return null as T
}
private fun anyLocalDate(): LocalDate = anyOf()

@Suppress("UNCHECKED_CAST")
private fun <T> eqOf(value: T): T {
    Mockito.eq(value)
    return value
}
