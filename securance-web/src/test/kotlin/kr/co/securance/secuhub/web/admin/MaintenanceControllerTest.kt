package kr.co.securance.secuhub.web.admin

import kr.co.securance.secuhub.domain.config.RetentionSwitch
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import jakarta.servlet.ServletException
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertIs
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@WebMvcTest(MaintenanceController::class)
@Import(MaintenanceController::class)
class MaintenanceControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var retentionSwitch: RetentionSwitch

    @MockitoBean
    private lateinit var scopeProvider: AccessScopeProvider

    @MockitoBean
    private lateinit var menuProvider: MenuProvider

    @Test
    @WithMockUser(username = "admin1")
    fun `선택하지 않은 상태는 꺼짐으로 보여준다`() {
        mockMvc.get("/admin/maintenance") { with(csrf()) }.andExpect {
            status { isOk() }
            model { attribute("enabled", false) }
            model { attribute("pageTitle", "DB 정리") }
            content { string(containsString("자동 삭제 켜기")) }
        }
    }

    @Test
    @WithMockUser(username = "admin1")
    fun `켜기를 선택하면 사용자 이름과 함께 저장한다`() {
        mockMvc.post("/admin/maintenance") {
            param("enabled", "true")
            with(csrf())
        }.andExpect {
            redirectedUrl("/admin/maintenance")
            flash { attributeExists("message") }
        }

        Mockito.verify(retentionSwitch).change(true, "admin1")
    }

    @Test
    @WithMockUser(username = "scoped")
    fun `권한 범위가 제한된 관리자는 바꿀 수 없다`() {
        Mockito.doThrow(AccessDeniedException("제한")).`when`(scopeProvider).requireUnrestricted()

        // 이 슬라이스에는 예외를 403으로 바꾸는 시큐리티 필터가 없어 거부 예외가 그대로 올라온다.
        val failure = assertThrows<ServletException> {
            mockMvc.post("/admin/maintenance") {
                param("enabled", "true")
                with(csrf())
            }
        }
        assertIs<AccessDeniedException>(failure.cause)

        Mockito.verify(retentionSwitch, Mockito.never()).change(anyBoolean(), anyString())
    }

    @Test
    @WithMockUser(username = "admin1")
    fun `설정 테이블이 없으면 적용할 SQL을 안내한다`() {
        `when`(retentionSwitch.current()).thenThrow(IllegalStateException("테이블 없음"))

        mockMvc.get("/admin/maintenance") { with(csrf()) }.andExpect {
            status { isOk() }
            content { string(containsString("V10__create_app_setting.sql")) }
        }
    }
}
