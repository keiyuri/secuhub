package kr.co.securance.secuhub.domain.config

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import kotlin.test.assertTrue

/**
 * 실제 MariaDB(개발 DB)에 대한 읽기 전용 통합 테스트. 접속 정보를 코드에 두지 않기 위해
 * 환경변수 `SECURANCE_DB_URL/USER/PASSWORD`가 있을 때만 실행된다(없으면 건너뜀).
 * `fail-on-missing=true`라 필수 객체가 하나라도 없으면 [DbSchemaStartupChecker.check]가 예외를 던진다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named = "SECURANCE_DB_URL", matches = ".+")
@Import(DbSchemaStartupChecker::class)
@TestPropertySource(
    properties = [
        "spring.datasource.url=\${SECURANCE_DB_URL}",
        "spring.datasource.username=\${SECURANCE_DB_USER}",
        "spring.datasource.password=\${SECURANCE_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=none",
        "securance.db-check.fail-on-missing=true",
    ],
)
class DbSchemaStartupCheckerMariaDbIT {

    @Autowired
    private lateinit var checker: DbSchemaStartupChecker

    @Test
    fun `실제 DB에 필수 테이블 시퀀스 프로시저가 모두 존재한다`() {
        checker.check() // 누락이 있으면 IllegalStateException
        assertTrue(true)
    }
}
