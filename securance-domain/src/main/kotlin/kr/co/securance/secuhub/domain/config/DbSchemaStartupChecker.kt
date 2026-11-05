package kr.co.securance.secuhub.domain.config

import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Table
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import javax.sql.DataSource

/**
 * 기동 시 필수 DB 객체(테이블/시퀀스/프로시저/함수)가 존재하는지 **조회만** 한다.
 *
 * 스키마 버전 체크·마이그레이션·객체 생성은 하지 않는다(DDL 금지) — 없으면 로그로만 알려
 * 운영자가 docs/sql/ 스크립트를 수동 적용하게 한다. 조회 자체가 실패해도 앱 기동은 막지 않는다.
 * `securance.db-check.fail-on-missing=true`면 누락 시 기동을 중단한다.
 *
 * 테이블 목록은 JPA 엔티티의 `@Table` 에서 도출해 엔티티와 점검 대상이 어긋나지 않게 한다.
 */
@Component
@ConditionalOnProperty(name = ["securance.db-check.enabled"], havingValue = "true", matchIfMissing = true)
class DbSchemaStartupChecker(
    private val dataSource: DataSource,
    private val entityManagerFactory: EntityManagerFactory,
    @Value("\${securance.db-check.fail-on-missing:false}") private val failOnMissing: Boolean,
    @Value("\${securance.db-check.sequences:tb_net_state_seq}") sequences: List<String>,
    @Value("\${securance.db-check.procedures:usp_net_check_data}") procedures: List<String>,
    @Value("\${securance.db-check.functions:}") functions: List<String>,
    @Value("\${securance.db-check.views:}") views: List<String>,
) : SmartInitializingSingleton {
    private val log = LoggerFactory.getLogger(javaClass)
    private val requiredSequences = sequences.clean()
    private val requiredProcedures = procedures.clean()
    private val requiredFunctions = functions.clean()
    private val requiredViews = views.clean()

    // 모든 싱글톤 생성 직후·SmartLifecycle(TCP 서버 등) 시작 전에 실행해, fail-on-missing=true일 때
    // 게이트 연결을 받기 전에 기동을 중단할 수 있게 한다(ApplicationReadyEvent는 이미 서버가 뜬 뒤다).
    override fun afterSingletonsInstantiated() = check()

    fun check() {
        val result = try {
            runCheck()
        } catch (e: Exception) {
            log.warn("DB 객체 점검을 수행하지 못했습니다(기동은 계속합니다): {}", e.message)
            return
        }
        if (result.isEmpty()) {
            log.info("DB 객체 점검 완료: 필수 테이블/시퀀스/프로시저/함수가 모두 존재합니다.")
            return
        }
        val msg = "DB 객체 누락: " + result.entries.joinToString("; ") { "${it.key}=${it.value}" } +
            " — docs/sql/ 스크립트를 수동 적용하세요."
        if (failOnMissing) throw IllegalStateException(msg)
        log.error(msg)
    }

    private fun runCheck(): Map<String, List<String>> {
        val tables = entityManagerFactory.metamodel.entities.mapNotNull { entity ->
            Table::class.java.let { entity.javaType.getAnnotation(it)?.name?.takeIf(String::isNotBlank) }
                ?: run { log.warn("@Table 이름이 없는 엔티티는 점검에서 제외됩니다: {}", entity.javaType.name); null }
        }.toSet()
        dataSource.connection.use { conn ->
            // 기본 스키마가 없으면 DATABASE()가 NULL이라 모든 객체가 누락으로 오판된다 — 점검 자체를 건너뛴다.
            check(conn.catalog != null) { "JDBC URL에 기본 스키마(DB명)가 없어 점검할 수 없습니다." }
            // 테이블·시퀀스·뷰는 MariaDB에서 information_schema.TABLES 에 함께 나온다.
            val existingTables = conn.queryNames(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()",
            )
            // 점검 대상이 없는 종류는 조회하지 않는다(기동 시 불필요한 왕복 방지).
            fun routines(type: String, required: Set<String>) =
                if (required.isEmpty()) emptySet() else conn.queryNames(
                    "SELECT routine_name FROM information_schema.routines " +
                        "WHERE routine_schema = DATABASE() AND routine_type = '$type'",
                )
            return findMissing(
                mapOf(
                    "테이블" to tables,
                    "시퀀스" to requiredSequences,
                    "뷰" to requiredViews,
                    "프로시저" to requiredProcedures,
                    "함수" to requiredFunctions,
                ),
                mapOf(
                    "테이블" to existingTables,
                    "시퀀스" to existingTables,
                    "뷰" to existingTables,
                    "프로시저" to routines("PROCEDURE", requiredProcedures),
                    "함수" to routines("FUNCTION", requiredFunctions),
                ),
            )
        }
    }

    private fun java.sql.Connection.queryNames(sql: String): Set<String> =
        createStatement().use { st -> st.executeQuery(sql).use { rs ->
            buildSet { while (rs.next()) add(rs.getString(1).lowercase()) }
        } }

    companion object {
        private fun List<String>.clean() = map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        /** 종류별 필수 이름 중 존재하지 않는 것만 모아 반환한다(대소문자 무시, 누락 없으면 빈 맵). */
        fun findMissing(
            required: Map<String, Set<String>>,
            existing: Map<String, Set<String>>,
        ): Map<String, List<String>> =
            required.mapValues { (kind, names) ->
                val have = existing[kind].orEmpty().map { it.lowercase() }.toSet()
                names.filter { it.lowercase() !in have }.sorted()
            }.filterValues { it.isNotEmpty() }
    }
}
