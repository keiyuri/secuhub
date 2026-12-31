package kr.co.securance.secuhub.web.dashboard

import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.web.common.DisplayFormatUtil
import kr.co.securance.secuhub.web.common.IpDisplayUtil
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

// UserControllerTest와 같은 이유로 @WebMvcTest가 기준으로 삼을 최소 설정을 이 패키지에 둔다.
@SpringBootConfiguration
@EnableAutoConfiguration
class DashboardWebTestConfiguration

/** 대시보드 템플릿을 실제로 렌더링한다 — 값이 없을 때(null)와 있을 때, 지도 배치를 확인한다. */
@WebMvcTest(DashboardController::class)
@Import(DashboardController::class, DashboardMapService::class, IpDisplayUtil::class, DisplayFormatUtil::class)
class DashboardRenderingTest {

    @Autowired private lateinit var mockMvc: MockMvc
    @MockitoBean private lateinit var dashboardService: DashboardService
    @MockitoBean private lateinit var menuProvider: MenuProvider
    @MockitoBean private lateinit var scopeProvider: AccessScopeProvider
    @MockitoBean private lateinit var systemStatusService: SystemStatusService
    @MockitoBean private lateinit var locationService: GateLocationService
    @MockitoBean private lateinit var groupService: GateGroupService

    @BeforeEach
    fun setUp() {
        `when`(menuProvider.menu()).thenReturn(emptyList())
        `when`(scopeProvider.allowedLanes()).thenReturn(null)
        `when`(systemStatusService.load()).thenReturn(SystemStatus(2, 5, HostStatus(65, 85, 5)))
    }

    private fun render(view: DashboardView): String {
        `when`(dashboardService.loadDashboard(null)).thenReturn(view)
        return mockMvc.get("/dashboard") { with(csrf()) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
    }

    private val failed = DashboardView(DashboardSummary(null, null, null, null), null)

    @Test
    @WithMockUser
    fun `읽은 값을 배너와 표에 그린다`() {
        val html = render(
            DashboardView(
                summary = DashboardSummary(3, 1, 2, 14, 4, 0, PeopleCount(12345, 4)),
                recentErrors = listOf(ActivityRow("192.0.2.1", 1, "", "2026-12-24 11:05", true, "모터 오류", "MAIN MOTOR", false)),
                banner = DashboardBanner(BannerLevel.CRIT, "미해결 장애 2건"),
                faultStats = listOf(FaultStat("fire", "화재 경보", 7000, 5)),
                eventStats = listOf(EventStat("02", "뒤따름", 6)),
                activities = listOf(ActivityRow("192.0.2.1", 2, "정문 2", "2026-12-24 11:06", false, "뒤따름", "뒤따름", false)),
            ),
        )

        assertContains(html, "■ 장애")
        assertContains(html, "text-bg-danger")
        assertContains(html, Regex("id=\"rt-people-remaining\"[^>]*>12,341<"))
        assertContains(html, "*.*.2.1")
        assertFalse(html.contains("192.0.2.1"), "장치명이 없을 때도 IP 원본을 화면에 내보내지 않는다")
        listOf("12,345", "7,000", "6,995").forEach { assertContains(html, ">$it<") }
        assertContains(html, "정문 2")
        assertContains(html, Regex("href=\"/reports/access\">통행 <"), "통행 수는 제어 명령 이력이 아니라 이용자 통계로 연결한다")
        assertContains(html, ">이벤트</span>")
        assertContains(html, Regex("id=\"rt-clients\"[^>]*>2 / 5<"))
        assertContains(html, "저장 공간 여유율 5%")
        assertContains(html, ">저장 공간 여유율</div>")
        // 서버 PC 수치는 반원 게이지다. 처음 그릴 때부터 값만큼 채운다.
        mapOf("cpu" to 65, "memory" to 85, "disk" to 5).forEach { (name, percent) ->
            assertContains(html, Regex("id=\"rt-host-$name-arc\"[^>]*stroke-dasharray=\"$percent 100\""))
        }
        // 여유율 5%는 경고다. 색만이 아니라 글자로도 알린다.
        assertContains(html, "class=\"rt-gauge rt-level-warning\" id=\"rt-host-disk-gauge\"")
        assertContains(html, Regex("id=\"rt-host-disk-level\"[^>]*>경고<"))
        // 사용률 65%는 주의, 85%는 경고다.
        listOf(Triple("cpu", "caution", "주의"), Triple("memory", "warning", "경고")).forEach { (name, level, label) ->
            assertContains(html, "class=\"rt-gauge rt-level-$level\" id=\"rt-host-$name-gauge\"")
            assertContains(html, Regex("id=\"rt-host-$name-level\"[^>]*>$label<"))
        }
        // SecurePro 모니터링 화면과 같은 배치 순서다. 게이트 트리는 배치도 왼쪽에 둔다.
        val order = listOf(
            "rt-banner", "rt-devices", "rt-recent-errors", "gate-tree", "rt-map-widget", "rt-fault-stats", "rt-event-stats",
            "rt-activities", "rt-host-stats", "rt-problems", "rt-ticker",
        ).map { html.indexOf("id=\"$it\"") }
        assertEquals(order.sorted(), order)
        // 화면 제목과 갱신 상태는 상단 바에 둔다. 갱신 상태는 로그인 아이디 왼쪽이다.
        val topbar = html.substringAfter("<nav").substringBefore("</nav>")
        val inTopbar = listOf("app-title", "rt-banner-updated", "rt-live", "rt-clock", "user-menu").map { topbar.indexOf(it) }
        assertFalse(inTopbar.contains(-1), "상단 바에 빠진 항목이 있다: $inTopbar")
        assertEquals(inTopbar.sorted(), inTopbar)
        // 마지막 갱신 시각은 휴대전화에서도 보여야 값이 멈춘 것을 알 수 있다. 좁은 화면은 아이콘과 시각만 둔다.
        assertContains(topbar, "id=\"rt-banner-updated\"></span>")
        assertContains(topbar, "aria-label=\"마지막 갱신\"")
        assertContains(topbar, Regex("id=\"rt-banner-age\" class=\"d-none d-md-inline"))
        // 긴 로그인 아이디(최대 20자)가 사용자 메뉴를 화면 밖으로 밀지 않는다.
        assertContains(topbar, "user-name")
        assertContains(topbar, Regex("<h1[^>]*app-title[^>]*>대시보드</h1>"))
        assertFalse(html.contains("<div class=\"app-content-header\""))
        // 왼쪽 메뉴는 기본이 아이콘 레일이다. 본문과 바닥글은 그 폭만큼 비켜서고 펼칠 때는 밀리지 않는다.
        assertContains(html, ".app-main, .app-footer { margin-inline-start: var(--menu-rail-width); }")
        // 휴대전화 폭에서는 레일이 본문을 좁히므로 감추고 ≡로만 연다.
        assertContains(html, Regex("@media \\(max-width: 575\\.98px\\) \\{\\s*\\.app-main, \\.app-footer \\{ margin-inline-start: 0; \\}\\s*body:not\\(\\.menu-drawer-open\\) \\.app-sidebar \\{ visibility: hidden; \\}"))
        // 종이에서 누를 수 없는 ≡·사용자 메뉴·건너뛰기 링크는 인쇄하지 않는다.
        assertContains(html, ".skip-links, .app-header [data-menu-toggle], .app-header .user-menu { display: none !important; }")
        // AdminLTE는 인쇄할 때 메뉴를 200px로 본문 흐름에 끼워 넣는다. 종이에는 메뉴도 레일 자리도 두지 않는다.
        assertContains(html, Regex("@media print \\{\\s*\\.app-sidebar \\{ display: none !important; \\}\\s*\\.app-main, \\.app-footer \\{ margin-inline-start: 0 !important; \\}"))
        assertContains(html, ">게이트 배치도</h3>")
        assertFalse(html.contains("게이트 지도"))
        assertFalse(order.contains(-1))
        // 알림 띠는 바닥글 자리에 두어 스크롤과 상관없이 화면 맨 아래에 남는다.
        assertContains(html, Regex("<footer[^>]*app-footer[^>]*rt-alert-bar[\\s\\S]*id=\"rt-ticker\"[\\s\\S]*</footer>"))
        assertEquals(2, html.split("<footer").size, "바닥글은 알림 띠 하나뿐이다")
        // 서버 문제가 많으면 행을 늘리지 않고 카드 안에서 스크롤하며, 키보드로도 내릴 수 있다.
        assertContains(html, Regex("rt-problem-card[\\s\\S]*tabindex=\"0\" role=\"region\" aria-label=\"서버 문제\"[\\s\\S]*id=\"rt-problems\""))
        assertContains(html, ".rt-problem-card > .card-body { max-height: 320px; overflow: auto; }")
        // 배치도를 크게 볼 때는 카드 높이 제한을 풀어 이미지가 원본 크기보다 커진다.
        assertContains(html, ".rt-map-card.maximized-card .rt-map img { width: 100%; max-height: none; }")
        // 아래에 고정한 알림 띠가 키보드 초점이나 게이트 명령 결과 알림창과 겹치지 않는다.
        assertContains(html, "html { scroll-padding-bottom: 4rem; }")
        assertContains(html, "body #gate-tree-toast { bottom: 4rem; }")
        // 장애 설명은 길 수 있다. 상태·발생 열만 한 줄로 두어야 내용 열이 좁아져 행이 높아지지 않는다.
        assertContains(html, ".rt-row-main table td:nth-child(-n+2) { white-space: nowrap; }")
        // 장애(4종)·이벤트(7종) 타일의 이름은 한 줄이다. 폭은 타일 수(4:7)를 따른다.
        assertContains(html, "#rt-fault-stats > div > :first-child, #rt-event-stats > div > :first-child { white-space: nowrap; }")
        assertContains(html, Regex("col-xl-5 col-xxl-4 d-flex[\\s\\S]*id=\"rt-fault-stats\"[\\s\\S]*col-xl-7 col-xxl-8 d-flex[\\s\\S]*id=\"rt-event-stats\""))
        // 최근 이벤트(8)와 서버 PC(4)는 1200px 창에서도 12칸을 채운다.
        assertContains(html, Regex("rt-row-feed\">\\s*<div class=\"col-xl-8 d-flex\">"))
        // 카드 본문이 두 번 렌더링되면 실시간 갱신이 앞쪽 하나에만 반영된다.
        listOf("rt-activities", "rt-recent-errors", "rt-fault-stats", "rt-event-stats", "rt-people-remaining", "rt-map-widget", "gate-tree")
            .forEach { assertEquals(2, html.split("id=\"$it\"").size, it) }
    }

    @Test
    @WithMockUser
    fun `읽지 못한 값은 0이 아니라 줄표와 안내로 보여 준다`() {
        val html = render(failed)

        assertContains(html, "◌ 확인 불가")
        assertContains(html, Regex("id=\"rt-people-in\"[^>]*>—<"))
        assertContains(html, Regex("id=\"rt-online-count\"[^>]*>—<"))
        assertContains(html, "목록을 읽지 못했습니다.")
        assertContains(html, "통계를 읽지 못했습니다.")
        assertContains(html, "표시할 위치가 없습니다.")
    }

    @Test
    @WithMockUser
    fun `지도에 그룹을 백분율로 놓고 놓이지 않은 그룹과 이미지가 없는 위치를 따로 알린다`() {
        val main = GateLocation(locId = 1L, locName = "본관", locMap = "map.png", locMapWidth = 800, locMapHeight = 400)
        val annex = GateLocation(locId = 2L, locName = "별관")
        `when`(locationService.findAllActive()).thenReturn(listOf(annex, main))
        `when`(locationService.mapImageName(main)).thenReturn("map.png")
        `when`(groupService.findAllActiveByLocation(null)).thenReturn(
            listOf(
                GateGroup(grpId = 1L, location = main, grpName = "정문", grpX = 100, grpY = 50),
                GateGroup(grpId = 2L, location = main, grpName = "후문"),
                GateGroup(grpId = 3L, location = main, grpName = "범위 밖", grpX = 900, grpY = 50),
                GateGroup(grpId = 4L, location = annex, grpName = "별관 그룹", grpX = 10, grpY = 10),
            ),
        )

        val html = render(failed)

        assertContains(html, "/loc-images/map.png")
        assertContains(html, "left:12.5%;top:12.5%;")
        assertContains(html, "left:100.0%;")
        assertContains(html, "배치도에 놓이지 않은 그룹 1개")
        assertContains(html, "등록된 배치도 이미지가 없습니다.")
        assertContains(html, "◌ 별관 그룹")
        assertContains(html, "id=\"rt-map-select\"")
        // 이미지는 놓이지 않은 그룹 목록이 길어져도 남는 높이 안에서 줄어든다.
        assertContains(html, Regex("<div class=\"rt-map-fit\">\\s*<div class=\"rt-map border\">"))
        // 이미지 가장자리의 표시가 잘리지 않게 위치 영역은 넘침을 자르지 않고, 긴 미배치 목록만 스크롤한다.
        assertContains(html, ".rt-map-location { flex: 1 1 0; min-height: 8rem; display: flex; flex-direction: column; }")
        assertContains(html, ".rt-map-fit ~ .rt-map-unplaced { max-height: 5.5rem; overflow: auto; }")
        assertContains(html, "class=\"mt-2 rt-map-unplaced\"")
        // 정상 상태 행도 미해결로 남으므로 장애만 보기를 켜야 마커의 건수와 이력이 맞는다.
        assertContains(html, "/reports/events?locId=1&amp;grpId=1&amp;resolveYn=N&amp;faultOnly=true")
        assertContains(html, "/reports/events?locId=2&amp;grpId=4&amp;resolveYn=N&amp;faultOnly=true")
        assertContains(html, Regex("/reports/events\\?resolveYn=N&(amp;)?faultOnly=true"))
    }
}
