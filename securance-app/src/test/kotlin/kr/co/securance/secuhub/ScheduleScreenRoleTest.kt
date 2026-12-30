package kr.co.securance.secuhub

import kr.co.securance.secuhub.domain.entity.AppUser
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.entity.GateTimeZone
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import kr.co.securance.secuhub.domain.repository.GateTimeZoneRepository
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 스케줄 화면은 누르면 403이 나는 장치 전송 버튼을 제어 권한이 없는 계정에 보여 주지 않는다. */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:schedule-screen-role;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "securance.db-check.enabled=false",
        "securance.server.port=0",
        "securance.clients.file=build/test-clients/schedule-screen-role.ctlg",
    ],
)
class ScheduleScreenRoleTest {
    @Autowired lateinit var context: WebApplicationContext
    @Autowired lateinit var users: AppUserRepository
    @Autowired lateinit var locations: GateLocationRepository
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var timeZones: GateTimeZoneRepository

    @Test
    fun `동기화 화면은 미전송 타임존의 확인값을 함께 보낸다`() {
        val password = "test-only-password"
        users.save(AppUser(userId = "syn", passwordHash = encoder.encode(password)!!, userName = "syn", authControl = true))
        timeZones.save(GateTimeZone(timezoneName = "야간", timezoneHexData = ""))
        val mvc = MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(springSecurity()).build()
        val session = mvc.perform(post("/login").with(csrf()).param("username", "syn").param("password", password))
            .andReturn().request.session as MockHttpSession

        val html = mvc.perform(get("/schedule").session(session)).andReturn().response.contentAsString
        val token = Regex("name=\"confirmStale\" value=\"([^\"]+)\"").find(html)!!.groupValues[1]

        assertTrue(html.contains("data-stale=\""), "확인창에 쓸 ID가 없다")
        // 목록 칸에 라벨·도움말이 달린 입력란을 넣으면 다른 열이 한 글자 폭으로 눌린다.
        val table = html.substringAfter("<table").substringBefore("</table>")
        assertTrue("name=\"reauthPassword\"" in table, "삭제할 때 재인증 비밀번호를 보낼 수 없다")
        assertTrue("form-text" !in table && "<label" !in table, table)
        fun sync(confirm: String) = mvc.perform(
            post("/schedule/timezones/sync").with(csrf()).session(session).param("confirmStale", confirm),
        ).andReturn().flashMap["errorMessage"] as String
        assertTrue("다시" in sync(""))
        // 확인값이 맞으면 다음 검사(대상 게이트 없음)까지 간다.
        assertTrue("게이트가 없습니다" in sync(token))
    }

    @Test
    fun `장치 전송 버튼은 제어 권한이 있을 때만 보인다`() {
        val password = "test-only-password"
        val hash = encoder.encode(password)!!
        users.save(AppUser(userId = "adm", passwordHash = hash, userName = "adm", authAdmin = true))
        users.save(AppUser(userId = "ctl", passwordHash = hash, userName = "ctl", authControl = true))
        val locId = locations.save(GateLocation(locName = "본관")).locId!!
        val mvc = MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(springSecurity()).build()
        val sendActions = listOf("/schedule/apply", "/schedule/reset", "/schedule/timezones/sync")

        for ((user, visible) in listOf("adm" to false, "ctl" to true)) {
            val session = mvc.perform(post("/login").with(csrf()).param("username", user).param("password", password))
                .andReturn().request.session as MockHttpSession
            val html = mvc.perform(get("/schedule").param("locId", "$locId").session(session))
                .andReturn().response.contentAsString

            sendActions.forEach { assertEquals(visible, html.contains("action=\"$it\""), "$user $it") }
            assertEquals(!visible, html.contains("예약 적용·해제는 제어 권한이 필요합니다"), user)
        }
    }
}
