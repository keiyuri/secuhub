package kr.co.securance.secuhub.web.camera

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraGateServiceTest {
    private val jdbc = JdbcTemplate(DriverManagerDataSource("jdbc:h2:mem:camera-gates;DB_CLOSE_DELAY=-1", "sa", ""))
    private val service = CameraGateService(jdbc)

    @BeforeTest
    fun setUp() {
        jdbc.execute("DROP ALL OBJECTS")
        jdbc.execute("CREATE TABLE tb_gate_loc (loc_id BIGINT, use_yn CHAR(1))")
        jdbc.execute("CREATE TABLE tb_gate_grp (grp_id BIGINT, use_yn CHAR(1))")
        jdbc.execute(
            "CREATE TABLE tb_gate_dtl (dtl_id BIGINT, loc_id BIGINT, grp_id BIGINT, dtl_nm VARCHAR(20), " +
                "dtl_ip VARCHAR(20), dtl_lane_no INT, dtl_type INT, use_yn CHAR(1), analysis_yn CHAR(1))",
        )
        jdbc.execute("INSERT INTO tb_gate_loc VALUES (1, 'Y'), (2, 'N')")
        jdbc.execute("INSERT INTO tb_gate_grp VALUES (10, 'Y'), (20, 'N'), (30, 'Y')")
    }

    private fun lane(id: Long, name: String, loc: Long = 1, grp: Long = 10, use: String = "Y", analysis: String = "Y") {
        jdbc.update("INSERT INTO tb_gate_dtl VALUES (?, ?, ?, ?, '10.0.0.1', ?, 1, ?, ?)", id, loc, grp, name, id, use, analysis)
    }

    private fun names(kind: String, id: Long) = service.gates(kind, id).map { it.name }

    @Test
    fun `대시보드처럼 사용·제어 대상 게이트만 ID 순으로 싣는다`() {
        lane(1, "다")
        lane(2, "가")
        lane(3, "미사용", use = "N")
        lane(4, "제어 제외", analysis = "N")

        assertEquals(listOf("다", "가"), names("group", 10))
        assertEquals(emptyList(), names("gate", 4))
    }

    @Test
    fun `비활성 그룹이나 위치의 게이트는 싣지 않는다`() {
        lane(1, "비활성 그룹", grp = 20)
        lane(2, "비활성 위치", loc = 2, grp = 30)

        assertEquals(emptyList(), names("group", 20))
        assertEquals(emptyList(), names("gate", 2))
    }
}
