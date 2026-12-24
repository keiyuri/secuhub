package kr.co.securance.secuhub.web.control

import kr.co.securance.secuhub.domain.entity.DataSend
import org.thymeleaf.context.Context
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templateresolver.StringTemplateResolver
import kotlin.test.Test
import kotlin.test.assertEquals

/** 제어 이력 표의 확인 상태 칸 렌더링 검증. 화면 전체가 아니라 실제 템플릿의 그 칸만 잘라 쓴다. */
class ControlHistoryTemplateTest {

    private val cell = checkNotNull(javaClass.getResource("/templates/control/history.html")).readText()
        .let { it.substring(it.indexOf("<td th:switch=\"\${row.chkYn}\">")) }
        .let { it.substring(0, it.indexOf("</td>") + "</td>".length) }

    private fun render(chkYn: String, modUser: String?): String {
        val engine = SpringTemplateEngine().apply { setTemplateResolver(StringTemplateResolver()) }
        val row = DataSend(sndDate = "20261224", dtlIp = "192.168.0.10", dtlLaneNo = 1, sndYn = "N", chkYn = chkYn).also { it.modUser = modUser }
        return engine.process(cell, Context().apply { setVariable("row", row) }).replace(Regex("<[^>]+>"), "").trim()
    }

    @Test
    fun `취소된 명령은 실패와 구분해 보여 준다`() {
        assertEquals("취소", render("X", "SEND_CANCEL"))
        assertEquals("실패·차단", render("X", "AUTO_BLOCK"))
        assertEquals("실패·차단", render("X", null))
        assertEquals("대기", render("N", null))
    }
}
