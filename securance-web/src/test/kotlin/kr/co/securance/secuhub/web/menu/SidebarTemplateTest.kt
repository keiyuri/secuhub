package kr.co.securance.secuhub.web.menu

import org.springframework.context.support.GenericApplicationContext
import org.thymeleaf.context.Context
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.spring6.templateresolver.SpringResourceTemplateResolver
import org.thymeleaf.templatemode.TemplateMode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 사이드바/SmallBox 프래그먼트 렌더링 검증.
 *
 * 템플릿은 컴파일 검사를 받지 않아 표현식 오류가 런타임까지 숨는다. 특히 비활성 메뉴
 * (`MenuNode.enabled = false` → 링크 `#` + "준비중" 배지) 처리는 중첩 삼항식을 쓰므로
 * 실제 SpEL 평가로 확인한다. 프로덕션과 동일하게 [SpringTemplateEngine](SpEL)을 사용한다.
 */
class SidebarTemplateTest {

    private val engine: SpringTemplateEngine = run {
        val appContext = GenericApplicationContext().apply { refresh() }
        val resolver = SpringResourceTemplateResolver().apply {
            setApplicationContext(appContext)
            prefix = "classpath:/templates/"
            suffix = ".html"
            templateMode = TemplateMode.HTML
            isCacheable = false
        }
        SpringTemplateEngine().apply { setTemplateResolver(resolver) }
    }

    private fun renderSidebar(menu: List<MenuNode>, currentPath: String): String {
        val context = Context().apply {
            setVariable("menu", menu)
            setVariable("currentPath", currentPath)
        }
        return engine.process("fragments/sidebar", context)
    }

    @Test
    fun `활성 메뉴는 실제 경로로 링크된다`() {
        val html = renderSidebar(listOf(MenuNode.Item("대시보드", "/dashboard", icon = "bi-speedometer2")), "/dashboard")

        assertContains(html, "href=\"/dashboard\"")
        assertContains(html, "active")
        assertFalse(html.contains("준비중"), "활성 메뉴에는 준비중 배지가 붙지 않아야 한다")
    }

    @Test
    fun `비활성 메뉴는 링크가 죽고 준비중 배지가 붙는다`() {
        val html = renderSidebar(listOf(MenuNode.Item("사용자 관리", "/admin/users", enabled = false)), "/dashboard")

        assertContains(html, "준비중")
        assertContains(html, "disabled")
        assertContains(html, "href=\"#\"")
        assertFalse(html.contains("href=\"/admin/users\""), "비활성 메뉴는 실제 경로로 링크되면 안 된다(404 방지)")
    }

    @Test
    fun `그룹 하위의 비활성 메뉴도 동일하게 처리된다`() {
        val html = renderSidebar(
            listOf(
                MenuNode.Group(
                    "게이트 관리",
                    icon = "bi-door-open",
                    children = listOf(MenuNode.Item("연결 상태", "/gates/net-state", enabled = false)),
                ),
            ),
            "/dashboard",
        )

        assertContains(html, "연결 상태")
        assertContains(html, "준비중")
        assertFalse(html.contains("href=\"/gates/net-state\""))
    }

    @Test
    fun `MenuProvider가 노출하는 링크 중 살아있는 것은 대시보드뿐이다`() {
        // 1차 스캐폴드에는 DashboardController만 있으므로, 그 외 경로가 링크로 새어나가면 404가 된다.
        val html = renderSidebar(MenuProvider().menu(), "/dashboard")

        listOf("/gates/locations", "/gates/details", "/gates/net-state", "/control/history", "/admin/users")
            .forEach { path ->
                assertFalse(html.contains("href=\"$path\""), "$path 링크가 아직 노출되고 있습니다(404)")
            }
        assertTrue(html.contains("href=\"/dashboard\""))
    }

    @Test
    fun `SmallBox는 url이 샵이면 링크 대신 준비중을 렌더링한다`() {
        val context = Context().apply {
            setVariable("title", 3)
            setVariable("text", "미해결 오류")
            setVariable("icon", "bi-exclamation-triangle")
            setVariable("theme", "warning")
            setVariable("url", "#")
            setVariable("urlText", "자세히")
        }
        val html = engine.process("fragments/widgets/small-box", context)

        assertContains(html, "준비중")
        assertFalse(html.contains("small-box-footer link-light"), "비활성 SmallBox는 링크로 렌더링되면 안 된다")
    }

    @Test
    fun `SmallBox는 정상 url이면 링크를 렌더링한다`() {
        val context = Context().apply {
            setVariable("title", 3)
            setVariable("text", "온라인 게이트")
            setVariable("icon", "bi-hdd-network")
            setVariable("theme", "success")
            setVariable("url", "/dashboard")
            setVariable("urlText", "자세히")
        }
        val html = engine.process("fragments/widgets/small-box", context)

        assertContains(html, "href=\"/dashboard\"")
        assertFalse(html.contains("준비중"))
    }
}
