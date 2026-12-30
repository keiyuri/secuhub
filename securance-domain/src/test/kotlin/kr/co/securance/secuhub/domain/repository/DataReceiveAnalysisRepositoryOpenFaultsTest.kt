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
        fault { descOperation01 = "S01"; grpId = oldId }
        entityManager.clear()

        val counts = repository.countOpenFaultsByGroup(listOf(current, oldId), SINCE)

        assertEquals(listOf(current to 1L), counts.map { (it[0] as Number).toLong() to (it[1] as Number).toLong() })
    }

    @Test
    fun `장애 설명이 없는 상태 행은 세지 않고 화재는 장애가 아니라 경보로 센다`() {
        val group = gate()
        entityManager.persistAndFlush(sample())
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        val fault = entityManager.persistAndFlush(sample())
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET has_error_event = TRUE WHERE anal_id = ${fault.analId}")
            .executeUpdate()
        entityManager.clear()

        val result = repository.countOpenFaultsByGroup(listOf(group), SINCE)

        assertEquals(1L, (result.single()[1] as Number).toLong())
        assertEquals(1L, (repository.countOpenAlarmsByGroup(listOf(group), SINCE).single()[1] as Number).toLong())
    }

    @Test
    fun `확인 표시 열은 있는 DB에서만 읽는다`() {
        val row = entityManager.persistAndFlush(sample())
        assertEquals(0L, repository.countFireCloseColumn())

        val jdbc = entityManager.entityManager
        jdbc.createNativeQuery("ALTER TABLE tb_data_rcv_anal ADD COLUMN fire_close_yn CHAR(1) DEFAULT 'N'").executeUpdate()
        try {
            jdbc.createNativeQuery("UPDATE tb_data_rcv_anal SET fire_close_yn = 'Y' WHERE anal_id = ${row.analId}").executeUpdate()
            assertEquals(1L, repository.countFireCloseColumn())
            assertEquals("Y", repository.findFireCloseYn(requireNotNull(row.analId), row.analDate))
        } finally {
            // DDL이 트랜잭션을 커밋하므로 다른 시험에 남지 않게 행과 열을 직접 지운다.
            jdbc.createNativeQuery("DELETE FROM tb_data_rcv_anal WHERE anal_id = ${row.analId}").executeUpdate()
            jdbc.createNativeQuery("ALTER TABLE tb_data_rcv_anal DROP COLUMN fire_close_yn").executeUpdate()
        }
    }

    @Test
    fun `화재와 비상은 장애 목록에 없고 알림과 경보 레인에 나온다`() {
        gate()
        entityManager.persistAndFlush(sample().apply { analTp = "EVT" })
        val fire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analTp = "EVT" })
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analTp = "EVT"; resolveYn = "Y" })
        entityManager.clear()

        val emergency = entityManager.persistAndFlush(sample().apply { analTp = "EVT"; descGateStatus12 = "EMERGENCY" })
        entityManager.clear()

        assertEquals(emptyList<Long?>(), openFaults())
        assertEquals(listOf(fire.analId, emergency.analId), repository.findNewUnresolvedErrors(0L, page).map { it.analId })
        assertEquals(1, repository.findAlarmLanes(SINCE).size)
        assertEquals(1, repository.findBurningLanes(SINCE).size)
    }

    /** 단독 스키마는 상태 열이 NULL을 허용한다. NULL을 화재·비상 있음처럼 걸러 내면 옛 행의 장애가 리셋으로도 풀리지 않는다. */
    @Test
    fun `화재 비상 열이 NULL인 장애도 리셋으로 해제한다`() {
        val now = LocalDateTime.now()
        val resolvers = listOf<Pair<DataReceiveAnalysis.() -> Unit, () -> Int>>(
            { it: DataReceiveAnalysis -> it.analDataObjectCode = "4E" } to
                { repository.resolveAllErrors("192.168.0.10", 1, SINCE, "202612312359", "admin", now) },
            { it: DataReceiveAnalysis -> it.descOperation01 = "S01" } to
                { repository.resolveSensorErrors("192.168.0.10", 1, SINCE, "202612312359", "admin", now) },
            { it: DataReceiveAnalysis -> it.descGateStatus10 = "MOTOR" } to
                { repository.resolveMotorErrors("192.168.0.10", 1, SINCE, "202612312359", "admin", now) },
            { it: DataReceiveAnalysis -> it.analDataObjectCode = "4E" } to
                { repository.resolvePowerErrors("192.168.0.10", 1, SINCE, "202612312359", "admin", now) },
        )
        for ((fill, resolve) in resolvers) {
            val row = entityManager.persistAndFlush(sample().apply(fill))
            nullAlarmCells(row)
            assertEquals(1, resolve())
        }
    }

    @Test
    fun `한쪽 열이 NULL인 화재도 신호가 꺼지면 종료 시각을 적는다`() {
        val row = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET desc_gate_status12 = NULL WHERE anal_id = ${row.analId}").executeUpdate()
        entityManager.clear()

        assertEquals(1, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, true, false, false, LocalDateTime.now()))
    }

    private fun nullAlarmCells(row: DataReceiveAnalysis) {
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET desc_gate_status07 = NULL, desc_gate_status12 = NULL WHERE anal_id = ${row.analId}")
            .executeUpdate()
        entityManager.clear()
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
        // 화재는 다른 이벤트처럼 이력에 남지만, 쓰지 않는 장치라 경보로는 잡지 않는다.
        assertEquals(2, repository.findActivities(SINCE, false, emptyList(), page).size)
        assertEquals(event.analId, repository.findActivities(SINCE, false, emptyList(), page).first().analId)
        assertEquals(0, repository.findAlarmLanes(SINCE).size)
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

        val count = repository.resolvePowerErrors("192.168.0.10", 1, SINCE, UNTIL, "SYSTEM", LocalDateTime.now())

        assertEquals(1, count)
        assertEquals(listOf(otherLane.analId), openFaults())
        assertEquals("N", reload(fire).resolveYn)
    }

    private fun reload(row: DataReceiveAnalysis): DataReceiveAnalysis {
        entityManager.clear()
        return requireNotNull(entityManager.find(DataReceiveAnalysis::class.java, requireNotNull(row.analId)))
    }

    @Test
    fun `센서와 모터 해제는 화재나 비상이 함께 있는 행을 남긴다`() {
        gate()
        val motorOnly = entityManager.persistAndFlush(sample().apply { descGateStatus10 = "MAIN MOTOR ERROR" })
        val withFire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descGateStatus10 = "MAIN MOTOR ERROR" })
        val withEmergency = entityManager.persistAndFlush(
            sample().apply { descGateStatus12 = "EMERGENCY"; descGateStatus10 = "MAIN MOTOR ERROR"; descOperation01 = "S00" },
        )
        val now = LocalDateTime.now()

        assertEquals(1, repository.resolveMotorErrors("192.168.0.10", 1, SINCE, UNTIL, "SYSTEM", now))
        assertEquals(0, repository.resolveSensorErrors("192.168.0.10", 1, SINCE, UNTIL, "SYSTEM", now))
        assertEquals(listOf("Y", "N", "N"), listOf(motorOnly, withFire, withEmergency).map { reload(it).resolveYn })

        // 운영자 리셋이어도 부분 리셋은 화재·비상을 확인한 것이 아니다.
        assertEquals(0, repository.resolveMotorErrors("192.168.0.10", 1, SINCE, UNTIL, "admin", now))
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

        assertEquals(1, repository.clearEndedFireEmergency("192.168.0.10", 1, SINCE, "admin", at.plusHours(2), listOf(-1L), SINCE))
        assertEquals("Y" to "admin", reload(fire).let { it.resolveYn to it.resolveUser })
        assertEquals("N", reload(emergency).resolveYn)
        // 해제 뒤 남은 것을 알릴 때 쓴다. 켜져 있는 비상 1건만 남는다.
        assertEquals(1L, repository.countOpenFireEmergency("192.168.0.10", 1))
        assertEquals(0L, repository.countOpenFireEmergency("192.168.0.10", 2))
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
    fun `화재와 비상이 한 행에 있으면 둘 다 꺼져야 종료로 적는다`() {
        gate()
        val both = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descGateStatus12 = "EMERGENCY" })
        val at = LocalDateTime.of(2026, 12, 22, 1, 0)

        assertEquals(0, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, true, false, true, at))
        assertEquals(null, reload(both).resolveDate)
        assertEquals(1, repository.markFireEmergencyEnded("192.168.0.10", 1, SINCE, true, true, true, at))
        assertEquals("N" to at, reload(both).let { it.resolveYn to it.resolveDate })
    }

    @Test
    fun `게이트 전체 리셋은 전원 장애도 풀지만 화재가 있는 행은 남긴다`() {
        gate()
        entityManager.persistAndFlush(sample().apply { analDataObjectCode = "4E" })
        fault { descOperation01 = "S00" }
        val fire = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))
        // 센서 장애가 섞인 화재 행은 경보 해제 길(신호 꺼짐·확인)로만 푼다.
        val mixed = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { descOperation01 = "S00" })
        entityManager.clear()

        assertEquals(2, repository.resolveAllErrors("192.168.0.10", 1, SINCE, UNTIL, "admin", LocalDateTime.now()))
        assertEquals(listOf("N", "N"), listOf(fire, mixed).map { reload(it).resolveYn })
    }

    @Test
    fun `화재 비상 해제는 신호가 꺼진 행만 풀고 지정한 미확인 행은 남긴다`() {
        gate()
        val off = LocalDateTime.of(2026, 12, 22, 1, 0)
        val unconfirmed = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { resolveDate = off })
        val confirmed = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { resolveDate = off })
        val ringing = entityManager.persistAndFlush(sample(fire = "FIRE ALARM"))

        assertEquals(1, repository.clearEndedFireEmergency("192.168.0.10", 1, SINCE, "admin", off.plusHours(1), listOf(unconfirmed.analId!!), SINCE))
        assertEquals(listOf("N", "Y", "N"), listOf(unconfirmed, confirmed, ringing).map { reload(it).resolveYn })
    }

    @Test
    fun `7일 넘게 갱신 없는 화재 비상은 종료 시각이 없어도 해제한다`() {
        gate()
        // 더 갱신되지 않는 행은 종료 시각이 영영 적히지 않는다.
        val stale = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analDate = "202612142359" })
        val ringing = entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analDate = SINCE })

        assertEquals(1, repository.clearEndedFireEmergency("192.168.0.10", 1, ALL, "admin", LocalDateTime.now(), listOf(-1L), SINCE))
        assertEquals(listOf("Y", "N"), listOf(stale, ringing).map { reload(it).resolveYn })
    }

    @Test
    fun `권한 범위가 제한되면 그 레인의 장애와 이벤트만 읽는다`() {
        gate()
        gate(lane = 2)
        val first = fault { descOperation01 = "S01" }
        fault { descOperation01 = "S01"; dtlLaneNo = 2 }
        entityManager.clear()
        val keys = listOf("192.168.0.10/1")

        assertEquals(listOf(first.analId), repository.findOpenFaults(SINCE, true, keys, page).map { it.analId })
        assertEquals(listOf(first.analId), repository.findActivities(SINCE, true, keys, page).map { it.analId })
    }

    @Test
    fun `유형별로 발생과 해결을 나누어 세고 표시가 여럿이면 우선하는 유형 하나로 센다`() {
        gate()
        fault { descGateStatus07 = "FIRE ALARM"; descGateStatus10 = "MAIN MOTOR ERROR" }
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { resolveYn = "Y" })
        fault { descGateStatus11 = "SLAVE MOTOR ERROR" }
        fault { descGateStatus09 = "SUB BOARD COMMUNICATION ERROR" }
        fault { descOperation01 = "S01"; descGateStatus12 = "EMERGENCY" }
        entityManager.persistAndFlush(sample().apply { descGateStatus12 = "EMERGENCY" })
        entityManager.persistAndFlush(sample(fire = "FIRE ALARM").apply { analDate = "202612140000" }) // 기간 밖
        entityManager.clear()

        val counts = repository.countFaultsByLane(SINCE).associate { it.faultType to (it.total to it.resolved) }

        // 화재·비상만 있는 행은 장애가 아니다. 모터 장애와 겹친 화재 행은 모터로 센다.
        assertEquals(mapOf("motor" to (2L to 0L), "comm" to (1L to 0L), "sensor" to (1L to 0L)), counts)
    }

    @Test
    fun `이벤트는 유형마다 세고 일반 개폐만 있는 행은 뺀다`() {
        event { descGateStatus01 = "BACK RUSH"; descGateStatus02 = "TAILING" }
        event { descGateStatus01 = "BACK RUSH" }
        event { descGateStatus05 = "OPEN" }
        entityManager.clear()

        val counts = repository.countEventsByLane(SINCE).single()

        assertEquals(listOf(2L, 1L, 0L), listOf(counts.c01, counts.c02, counts.c07))
        assertEquals(2, repository.findActivities(SINCE, false, emptyList(), page).size)
    }

    @Test
    fun `최근 목록은 장애와 이벤트를 섞어 최신순으로 읽고 해결된 장애도 넣는다`() {
        gate()
        val event = event { descGateStatus02 = "TAILING"; analDate = "202612230000" }
        val resolved = fault { descOperation01 = "S01"; resolveYn = "Y" }
        val newest = event { descGateStatus07 = "FIRE ALARM"; analDate = "202612240000" }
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
        const val ALL = "000000000000"
    }
}
