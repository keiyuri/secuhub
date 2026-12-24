package kr.co.securance.secuhub.domain.repository

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.test.context.TestPropertySource
import kotlin.test.assertTrue

/**
 * 창 함수를 쓰는 네이티브 조회가 H2가 아닌 실제 MariaDB에서도 실행되는지 확인하는 읽기 전용 시험.
 * 환경변수 `SECURANCE_DB_URL/USER/PASSWORD`가 있을 때만 실행된다(없으면 건너뜀).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named = "SECURANCE_DB_URL", matches = ".+")
@TestPropertySource(
    properties = [
        "spring.datasource.url=\${SECURANCE_DB_URL}",
        "spring.datasource.username=\${SECURANCE_DB_USER}",
        "spring.datasource.password=\${SECURANCE_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=none",
    ],
)
class DataSendRepositoryMariaDbIT {

    @Autowired
    private lateinit var repository: DataSendRepository

    @Test
    fun `대기열 조회가 실제 DB에서 실행된다`() {
        // 문서용 주소(RFC 5737)라 실제 게이트의 행은 나오지 않는다.
        assertTrue(repository.findSendableCommands(listOf("192.0.2.1"), 10).isEmpty())
    }
}
