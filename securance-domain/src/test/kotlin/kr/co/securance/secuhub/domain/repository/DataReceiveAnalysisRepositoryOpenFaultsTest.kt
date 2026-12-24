package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.data.domain.PageRequest
import org.springframework.test.context.TestPropertySource
import java.time.LocalDateTime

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
    fun `게이트를 옮기면 옮기기 전 장애도 현재 그룹에서 센다`() {
        val current = gate()
        val old = entityManager.persistAndFlush(GateGroup(location = GateLocation(locName = "별관").let(entityManager::persistAndFlush), grpName = "2층"))
        val oldId = requireNotNull(old.grpId)
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { grpId = oldId })
        entityManager.clear()

        val counts = repository.countOpenFaultsByGroup(listOf(current, oldId), SINCE)

        assertEquals(listOf(current to 1L), counts.map { (it[0] as Number).toLong() to (it[1] as Number).toLong() })
    }

    @Test
    fun `장애 설명이 없는 상태 행은 세지 않고 센서 모터 장애와 화재만 센다`() {
        val group = gate()
        entityManager.persistAndFlush(sample())
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        val fault = entityManager.persistAndFlush(sample())
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET has_error_event = TRUE WHERE anal_id = ${fault.analId}")
            .executeUpdate()
        entityManager.clear()

        val result = repository.countOpenFaultsByGroup(listOf(group), SINCE)

        assertEquals(2L, (result.single()[1] as Number).toLong())
    }

    @Test
    fun `이벤트로 분류된 화재도 목록과 알림에 나온다`() {
        gate()
        entityManager.persistAndFlush(sample().apply { analTp = "EVT" })
        val fire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analTp = "EVT" })
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analTp = "EVT"; resolveYn = "Y" })
        entityManager.clear()

        assertEquals(listOf(fire.analId), openFaults())
        assertEquals(listOf(fire.analId), repository.findNewUnresolvedErrors(0L, page).map { it.analId })
    }

    @Test
    fun `전원 장애는 다른 표시가 없어도 장애로 본다`() {
        val group = gate()
        val power = entityManager.persistAndFlush(sample().apply { analDataObjectCode = "4E" })
        entityManager.clear()

        assertEquals(listOf(power.analId), openFaults())
        assertEquals(listOf(power.analId), repository.findNewUnresolvedErrors(0L, page).map { it.analId })
        assertEquals(1L, (repository.countOpenFaultsByGroup(listOf(group), SINCE).single()[1] as Number).toLong())
        assertEquals("power", repository.countFaultsByLane(SINCE).single().faultType)
    }

    @Test
    fun `등록하지 않았거나 사용을 끈 장치의 장애는 세지 않는다`() {
        val group = gate(useYn = false)
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { dtlLaneNo = 9 })
        flagged("has_status_event") { descGateStatus07 = "FIRE ALARM"; analTp = "EVT" }
        val event = event { descGateStatus02 = "TAILING"; errType = 0 }
        entityManager.clear()

        assertEquals(emptyList<Long?>(), openFaults())
        assertEquals(0, repository.countFaultsByLane(SINCE).size)
        // 지도 마커와 최근 목록도 같은 기준이어야 배너가 "정상"인데 장애가 보이는 일이 없다.
        assertEquals(0, repository.countOpenFaultsByGroup(listOf(group), SINCE).size)
        assertEquals(listOf(event.analId), repository.findActivities(SINCE, false, emptyList(), page).map { it.analId })
    }

    @Test
    fun `위치나 그룹의 사용을 끈 장치의 장애도 세지 않는다`() {
        val groups = listOf(gate(lane = 1, groupUseYn = false), gate(lane = 2, locationUseYn = false))
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { dtlLaneNo = 2 })
        entityManager.clear()

        assertEquals(emptyList<Long?>(), openFaults())
        assertEquals(0, repository.countFaultsByLane(SINCE).size)
        assertEquals(0, repository.countOpenFaultsByGroup(groups, SINCE).size)
        assertEquals(0, repository.findActivities(SINCE, false, emptyList(), page).size)
        // 화면 어디에도 없는 장치의 팝업은 확인할 방법이 없다.
        assertEquals(0, repository.findNewUnresolvedErrors(0L, page).size)
    }

    @Test
    fun `전원 장애 해제는 그 레인의 전원 장애만 푼다`() {
        gate()
        gate(lane = 2)
        entityManager.persistAndFlush(sample().apply { analDataObjectCode = "4E" })
        val otherLane = entityManager.persistAndFlush(sample().apply { analDataObjectCode = "4E"; dtlLaneNo = 2 })
        val fire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        entityManager.clear()

        val count = repository.resolvePowerErrors("192.168.0.10", 1, SINCE, UNTIL, "SYSTEM", LocalDateTime.now(), true)

        assertEquals(1, count)
        assertEquals(setOf(otherLane.analId, fire.analId), openFaults().toSet())
    }

    private fun reload(row: DataReceiveAnalysis): DataReceiveAnalysis {
        entityManager.clear()
        return requireNotNull(entityManager.find(DataReceiveAnalysis::class.java, requireNotNull(row.analId)))
    }

    @Test
    fun `자동 해제는 화재나 비상이 함께 있는 행을 남기고 운영자 해제는 푼다`() {
        gate()
        val motorOnly = entityManager.persistAndFlush(sample().apply { descGateStatus10 = "MAIN MOTOR ERROR" })
        val withFire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descGateStatus10 = "MAIN MOTOR ERROR" })
        val withEmergency = entityManager.persistAndFlush(
            sample().apply { descGateStatus12 = "EMERGENCY"; descGateStatus10 = "MAIN MOTOR ERROR"; descOperation01 = "S00" },
        )
        val now = LocalDateTime.now()

        assertEquals(1, repository.resolveMotorErrors("192.168.0.10", 1, SINCE, UNTIL, "SYSTEM", now, true))
        assertEquals(0, repository.resolveSensorErrors("192.168.0.10", 1, SINCE, UNTIL, "SYSTEM", now, true))
        assertEquals(listOf("Y", "N", "N"), listOf(motorOnly, withFire, withEmergency).map { reload(it).resolveYn })

        assertEquals(2, repository.resolveMotorErrors("192.168.0.10", 1, SINCE, UNTIL, "admin", now, false))
    }

    @Test
    fun `화재 신호가 꺼지면 종료 시각만 적고 운영자가 리셋해야 풀린다`() {
        gate()
        val fire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        val emergency = entityManager.persistAndFlush(sample().apply { descGateStatus12 = "EMERGENCY" })
        val at = LocalDateTime.of(2026, 12, 22, 1, 0)

        assertEquals(1, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, true, false, false, at))
        assertEquals("N" to at, reload(fire).let { it.resolveYn to it.resolveDate })
        assertEquals(null, reload(emergency).resolveDate)
        assertEquals(0, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, true, false, false, at.plusHours(1)))
        assertEquals(0, repository.closeConfirmedFireEmergency("192.168.0.10", 1, SINCE, true, true, at))

        assertEquals(1, repository.resolveEndedFireEmergency("192.168.0.10", 1, SINCE, "admin", at.plusHours(2)))
        assertEquals("Y" to "admin", reload(fire).let { it.resolveYn to it.resolveUser })
        assertEquals("N", reload(emergency).resolveYn)
    }

    @Test
    fun `화재나 다른 장애가 이어지는 동안 비상만 꺼지면 종료로 적지 않는다`() {
        gate()
        val withFire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descGateStatus12 = "EMERGENCY" })
        val withMotor = fault { descGateStatus12 = "EMERGENCY"; descGateStatus10 = "MAIN MOTOR ERROR" }
        val alone = entityManager.persistAndFlush(sample().apply { descGateStatus12 = "EMERGENCY" })
        val at = LocalDateTime.of(2026, 12, 22, 1, 0)

        assertEquals(1, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, false, true, false, at))
        assertEquals(listOf(null, null, at), listOf(withFire, withMotor, alone).map { reload(it).resolveDate })

        assertEquals(1, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, false, true, true, at))
        assertEquals(1, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, true, true, true, at))
    }

    @Test
    fun `신호가 켜진 동안 확인한 화재 비상은 그 행의 신호가 모두 꺼질 때 마감한다`() {
        gate()
        val both = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descGateStatus12 = "EMERGENCY" })
        val at = LocalDateTime.of(2026, 12, 22, 1, 0)

        assertEquals(1, repository.confirmFireEmergency("192.168.0.10", 1, SINCE, "admin"))
        assertEquals("N", reload(both).resolveYn)
        assertEquals(0, repository.closeConfirmedFireEmergency("192.168.0.10", 1, SINCE, true, false, at))
        assertEquals(1, repository.closeConfirmedFireEmergency("192.168.0.10", 1, SINCE, true, true, at))
        assertEquals("Y" to "admin", reload(both).let { it.resolveYn to it.resolveUser })
    }

    @Test
    fun `게이트 전체 리셋은 전원 장애도 풀지만 화재만 있는 행은 남긴다`() {
        gate()
        entityManager.persistAndFlush(sample().apply { analDataObjectCode = "4E" })
        fault { descOperation01 = "S00" }
        val fire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        entityManager.clear()

        assertEquals(2, repository.resolveAllErrors("192.168.0.10", 1, SINCE, UNTIL, "admin", LocalDateTime.now()))
        assertEquals(listOf(fire.analId), openFaults())
    }

    @Test
    fun `권한 범위가 제한되면 그 레인의 장애와 이벤트만 읽는다`() {
        gate()
        gate(lane = 2)
        val first = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { dtlLaneNo = 2 })
        entityManager.clear()
        val keys = listOf("192.168.0.10/1")

        assertEquals(listOf(first.analId), repository.findOpenFaults(SINCE, true, keys, page).map { it.analId })
        assertEquals(listOf(first.analId), repository.findActivities(SINCE, true, keys, page).map { it.analId })
    }

    @Test
    fun `유형별로 발생과 해결을 나누어 세고 표시가 여럿이면 우선하는 유형 하나로 센다`() {
        gate()
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descGateStatus10 = "MAIN MOTOR ERROR" })
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { resolveYn = "Y" })
        fault { descGateStatus11 = "SLAVE MOTOR ERROR" }
        fault { descGateStatus09 = "SUB BOARD COMMUNICATION ERROR" }
        fault { descOperation01 = "S01"; descGateStatus12 = "EMERGENCY" }
        entityManager.persistAndFlush(sample().apply { descGateStatus12 = "EMERGENCY" })
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analDate = "202612140000" }) // 기간 밖
        entityManager.clear()

        val counts = repository.countFaultsByLane(SINCE).associate { it.faultType to (it.total to it.resolved) }

        assertEquals(
            mapOf("fire" to (2L to 1L), "motor" to (1L to 0L), "comm" to (1L to 0L), "sensor" to (1L to 0L), "emergency" to (1L to 0L)),
            counts,
        )
    }

    @Test
    fun `이벤트는 유형마다 세고 일반 개폐만 있는 행은 뺀다`() {
        event { descGateStatus01 = "BACK RUSH"; descGateStatus02 = "TAILING" }
        event { descGateStatus01 = "BACK RUSH" }
        event { descGateStatus05 = "OPEN" }
        entityManager.clear()

        val counts = repository.countEventsByLane(SINCE).single()

        assertEquals(listOf(2L, 1L, 0L), listOf(counts.c01, counts.c02, counts.c12))
        assertEquals(2, repository.findActivities(SINCE, false, emptyList(), page).size)
    }

    @Test
    fun `최근 목록은 장애와 이벤트를 섞어 최신순으로 읽고 해결된 장애도 넣는다`() {
        gate()
        val event = event { descGateStatus02 = "TAILING"; analDate = "202612230000" }
        val resolved = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { resolveYn = "Y" })
        val newest = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analDate = "202612240000" })
        entityManager.persistAndFlush(sample())
        entityManager.clear()

        assertEquals(
            listOf(newest.analId, event.analId, resolved.analId),
            repository.findActivities(SINCE, false, emptyList(), page).map { it.analId },
        )
    }

    private val page = PageRequest.of(0, 10)

    private fun openFaults() = repository.findOpenFaults(SINCE, false, emptyList(), page).map { it.analId }

    private fun gate(lane: Int = 1, useYn: Boolean = true, groupUseYn: Boolean = true, locationUseYn: Boolean = true): Long {
        val location = entityManager.persistAndFlush(GateLocation(locName = "본관", useYn = locationUseYn))
        val group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층", useYn = groupUseYn))
        entityManager.persistAndFlush(
            GateDetail(
                location = location, group = group, dtlIp = "192.168.0.10", dtlLaneNo = lane, dtlType = 1, useYn = useYn,
            ),
        )
        return requireNotNull(group.grpId)
    }

    /** 생성 컬럼은 H2 시험 스키마에서 계산되지 않으므로 직접 채운다. */
    private fun fault(edit: DataReceiveAnalysis.() -> Unit) = flagged("has_error_event", edit)

    private fun event(edit: DataReceiveAnalysis.() -> Unit) = flagged("has_status_event", edit)

    private fun flagged(column: String, edit: DataReceiveAnalysis.() -> Unit): DataReceiveAnalysis {
        val row = entityManager.persistAndFlush(sample().apply(edit))
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET $column = TRUE WHERE anal_id = ${row.analId}")
            .executeUpdate()
        return row
    }

    private companion object {
        const val SINCE = "202612150000"
        const val UNTIL = "202612312359"
    }
}
