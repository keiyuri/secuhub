package kr.co.securance.secuhub

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import java.io.File
import kotlin.test.assertEquals

/**
 * 배포 스크립트는 서버 자신(127.0.0.1)에서 기동을 확인한다. 클라이언트 자리가 다 찬 서버에서도
 * 그 확인이 성공해야 새 버전이 되돌려지지 않는다.
 */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:securance-deploy-check-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "securance.db-check.enabled=false",
        "securance.server.port=0",
        // 배포 서버 설정(deploy/linux/application.yml.example)과 같게 쓰지 않는 서비스는 점검에서 뺀다.
        "management.health.rabbit.enabled=false",
        "management.health.redis.enabled=false",
        "securance.clients.file=build/test-clients/deploy.ctlg",
    ],
)
class DeploymentHealthCheckTest {

    @Autowired
    private lateinit var webApplicationContext: WebApplicationContext

    @Test
    fun `클라이언트 자리가 다 차도 배포 스크립트의 기동 확인은 성공한다`() {
        File("build/test-clients").mkdirs()
        File("build/test-clients/deploy.ctlg").writeText((1..5).joinToString("") { "10.0.0.$it\n" })
        val script = File("../deploy/linux/install.sh").readText()
        val path = Regex("""CHECK_URL="http://127\.0\.0\.1:\${'$'}PORT(/[^"]*)"""").find(script)!!.groupValues[1]
        val mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
            .apply<DefaultMockMvcBuilder>(springSecurity()).build()

        val response = mockMvc.perform(get(path).with { it.apply { remoteAddr = "127.0.0.1" } }).andReturn().response

        assertEquals(200, response.status, "$path → ${response.contentAsString}")
    }
}
