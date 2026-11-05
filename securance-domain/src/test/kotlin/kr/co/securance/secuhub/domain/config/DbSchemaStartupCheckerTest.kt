package kr.co.securance.secuhub.domain.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DbSchemaStartupCheckerTest {

    @Test
    fun `누락된 객체만 종류별로 반환한다`() {
        val result = DbSchemaStartupChecker.findMissing(
            mapOf("테이블" to setOf("tb_a", "TB_B"), "프로시저" to setOf("usp_x")),
            mapOf("테이블" to setOf("tb_a", "tb_b"), "프로시저" to emptySet()),
        )
        assertEquals(mapOf("프로시저" to listOf("usp_x")), result)
    }

    @Test
    fun `모두 존재하면 빈 맵`() {
        assertTrue(DbSchemaStartupChecker.findMissing(mapOf("함수" to emptySet()), emptyMap()).isEmpty())
    }

    @Test
    fun `여러 종류가 동시에 누락되면 모두 보고하고 결과는 정렬된다`() {
        val result = DbSchemaStartupChecker.findMissing(
            mapOf("뷰" to setOf("v_b", "v_a"), "함수" to setOf("f1")),
            mapOf("뷰" to emptySet(), "함수" to emptySet()),
        )
        assertEquals(mapOf("뷰" to listOf("v_a", "v_b"), "함수" to listOf("f1")), result)
    }
}
