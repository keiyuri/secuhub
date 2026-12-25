package kr.co.securance.secuhub.config

import org.springframework.beans.factory.config.YamlPropertiesFactoryBean
import org.springframework.core.io.ClassPathResource
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DbCheckConfigTest {
    // 점검 목록에 스크립트가 만들지 않는 객체가 있으면, 절차대로 만든 DB에서도 기동 때마다 누락 오류가 남는다.
    @Test
    fun `DB 점검 목록의 객체는 모두 docs sql 스크립트가 만든다`() {
        val config = YamlPropertiesFactoryBean().apply { setResources(ClassPathResource("application.yml")) }.`object`!!
        val sqlDir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/sql") }.first { it.isDirectory }
        val sql = sqlDir.listFiles { file -> file.extension == "sql" }!!.joinToString("\n") { it.readText() }

        val missing = listOf("sequences", "views", "procedures", "functions").flatMap { kind ->
            config.getProperty("securance.db-check.$kind").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }.filterNot { name ->
            Regex("(?i)\\b(SEQUENCE|VIEW|PROCEDURE|FUNCTION)\\s+(IF\\s+NOT\\s+EXISTS\\s+)?`?$name`?(?![\\w])").containsMatchIn(sql)
        }

        assertTrue(sql.isNotEmpty())
        assertEquals(emptyList(), missing)
    }

    // OR이면 한쪽 모터만 고장 난 패킷이 방금 넣은 장애 행을 같은 호출에서 스스로 해제해, 모터 장애가 목록에 남지 않는다.
    @Test
    fun `분석 프로시저는 두 모터가 모두 정상일 때만 모터 장애를 해제한다`() {
        val routines = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/sql/routines.sql") }.first { it.isFile }.readText()

        val conditions = Regex("IF\\s+vB_GSt10\\s*=\\s*0\\s+(\\w+)\\s+vB_GSt11\\s*=\\s*0\\s+THEN").findAll(routines).map { it.groupValues[1] }.toList()

        assertEquals(listOf("AND"), conditions)
    }
}
