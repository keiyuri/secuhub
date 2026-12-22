package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.test.context.TestPropertySource

/**
 * 지도 장애 집계 회귀 테스트. 실장비는 정상 상태에도 오류 확인 바이트를 3으로 보내서
 * `err_type = 3 AND resolve_yn = 'N'`만으로는 모든 상태 행이 장애로 세어진다(테스트 DB에서 확인).
 */
@DataJpaTest
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class DataReceiveAnalysisRepositoryOpenFaultsTest {

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var repository: DataReceiveAnalysisRepository

    private fun sample(fire: String = "") = DataReceiveAnalysis(
        analDate = "202612220000",
        analTp = "STA",
        analType = "B",
        grpId = 1L,
        dtlIp = "192.168.0.10",
        dtlLaneNo = 1,
        rcvDate = "202612220000",
        errType = 3,
        resolveYn = "N",
    ).apply { descGateStatus07 = fire }

    @Test
    fun `장애 설명이 없는 상태 행은 세지 않고 센서 모터 장애와 화재만 센다`() {
        entityManager.persistAndFlush(sample())
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        val fault = entityManager.persistAndFlush(sample())
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET has_error_event = TRUE WHERE anal_id = ${fault.analId}")
            .executeUpdate()
        entityManager.clear()

        val result = repository.countOpenFaultsByGroup(listOf(1L), "202612150000")

        assertEquals(2L, (result.single()[1] as Number).toLong())
    }
}
