package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.TestJpaApplication
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.TestPropertySource
import java.time.LocalDate

/**
 * [EventSearchFilter.toSpecification] 회귀 테스트 — #9 SR_F_ViewEvent(이벤트 이력 조회) 화면의
 * "유형" 드롭다운(NOR/EVT/PLM/STA)이 실수로 파티션 키 `anal_tp` 대신 이름이 비슷한 `anal_type`
 * (레거시가 항상 `'B'`만 넣는 무관한 컬럼)을 조건으로 걸었던 버그(2026-08-14,
 * `docs/작업일지.md` 0030 참고 — `DashboardPushService`와 동일한 근본 원인) 재발을 막는다.
 * 이 버그가 있으면 "유형" 필터를 하나라도 선택하는 순간 결과가 항상 0건이었다.
 *
 * 같은 `report` 패키지의 [AccessReportControllerTest]가 private `TestReportWebApp`
 * (`@SpringBootConfiguration`)을 두고 있어, `@DataJpaTest`의 기본 설정 탐색(테스트 패키지에서
 * 위로 올라가며 가장 가까운 `@SpringBootConfiguration`을 찾음)이 그쪽을 먼저 찾아 리포지토리가
 * 하나도 등록되지 않는다 — `@ContextConfiguration`으로 [TestJpaApplication]을 명시해 우회한다.
 */
@DataJpaTest
@ContextConfiguration(classes = [TestJpaApplication::class])
@TestPropertySource(
    properties = [
        "spring.jpa.hibernate.ddl-auto=none",
    ],
)
class EventSearchFilterTest {

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var repository: DataReceiveAnalysisRepository

    private fun sample(
        analTp: String,
        locId: Long? = null,
        grpId: Long? = null,
        dtlIp: String = "192.168.0.10",
        resolveYn: String = "N",
    ) = DataReceiveAnalysis(
        analDate = "202608140000",
        analTp = analTp,
        dtlIp = dtlIp,
        dtlLaneNo = 1,
        rcvDate = "202608140000",
        errType = 3,
        resolveYn = resolveYn,
        locId = locId,
        grpId = grpId,
    )

    @Test
    fun `analType 필터는 anal_tp 컬럼으로 걸러낸다`() {
        val plm = entityManager.persistAndFlush(sample(analTp = "PLM"))
        entityManager.persistAndFlush(sample(analTp = "NOR")) // 필터 대상 밖 — 제외돼야 함
        entityManager.clear()

        val filter = EventSearchFilter(
            analType = "PLM",
            fromDate = LocalDate.of(2026, 8, 14),
            toDate = LocalDate.of(2026, 8, 14),
        )
        val result = repository.findAll(filter.toSpecification(), PageRequest.of(0, 10, Sort.by("analId")))

        assertEquals(1, result.totalElements)
        assertEquals(plm.analId, result.content.single().analId)
    }

    @Test
    fun `analType을 지정하지 않으면 유형 조건 없이 전체를 조회한다`() {
        entityManager.persistAndFlush(sample(analTp = "PLM"))
        entityManager.persistAndFlush(sample(analTp = "STA"))
        entityManager.clear()

        val filter = EventSearchFilter(
            analType = null,
            fromDate = LocalDate.of(2026, 8, 14),
            toDate = LocalDate.of(2026, 8, 14),
        )
        val result = repository.findAll(filter.toSpecification(), PageRequest.of(0, 10, Sort.by("analId")))

        assertEquals(2, result.totalElements)
    }

    // 2026-08-25 소스 전수 검토 지적 — analType 외 나머지 조건(locId/grpId/dtlIp/resolveYn)은
    // toSpecification()에서 실제로 조립되는데도 이 테스트에서 한 번도 검증되지 않았다.
    @Test
    fun `locId와 grpId를 지정하면 두 조건을 모두 만족하는 행만 조회된다`() {
        val target = entityManager.persistAndFlush(sample(analTp = "NOR", locId = 1L, grpId = 10L))
        entityManager.persistAndFlush(sample(analTp = "NOR", locId = 1L, grpId = 11L)) // grpId 불일치 — 제외돼야 함
        entityManager.persistAndFlush(sample(analTp = "NOR", locId = 2L, grpId = 10L)) // locId 불일치 — 제외돼야 함
        entityManager.clear()

        val filter = EventSearchFilter(
            locId = 1L,
            grpId = 10L,
            fromDate = LocalDate.of(2026, 8, 14),
            toDate = LocalDate.of(2026, 8, 14),
        )
        val result = repository.findAll(filter.toSpecification(), PageRequest.of(0, 10, Sort.by("analId")))

        assertEquals(1, result.totalElements)
        assertEquals(target.analId, result.content.single().analId)
    }

    @Test
    fun `dtlIp를 지정하면 해당 IP만 조회된다`() {
        val target = entityManager.persistAndFlush(sample(analTp = "NOR", dtlIp = "192.168.0.10"))
        entityManager.persistAndFlush(sample(analTp = "NOR", dtlIp = "192.168.0.11"))
        entityManager.clear()

        val filter = EventSearchFilter(
            dtlIp = "192.168.0.10",
            fromDate = LocalDate.of(2026, 8, 14),
            toDate = LocalDate.of(2026, 8, 14),
        )
        val result = repository.findAll(filter.toSpecification(), PageRequest.of(0, 10, Sort.by("analId")))

        assertEquals(1, result.totalElements)
        assertEquals(target.analId, result.content.single().analId)
    }

    @Test
    fun `장애만 보기는 대시보드의 미해결 장애와 같은 행을 최신순으로 고른다`() {
        val location = entityManager.persistAndFlush(GateLocation(locName = "본관"))
        val group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층"))
        fun gate(ip: String, useYn: Boolean) = entityManager.persistAndFlush(
            GateDetail(location = location, group = group, dtlIp = ip, dtlLaneNo = 1, dtlType = 1, useYn = useYn),
        )
        gate("192.168.0.10", useYn = true)
        gate("192.168.0.11", useYn = false)
        val closedLocation = entityManager.persistAndFlush(GateLocation(locName = "별관", useYn = false))
        val closedGroup = entityManager.persistAndFlush(GateGroup(location = location, grpName = "2층", useYn = false))
        val groupInClosed = entityManager.persistAndFlush(GateGroup(location = closedLocation, grpName = "1층"))
        entityManager.persistAndFlush(
            GateDetail(location = location, group = closedGroup, dtlIp = "192.168.0.13", dtlLaneNo = 1, dtlType = 1),
        )
        entityManager.persistAndFlush(
            GateDetail(location = closedLocation, group = groupInClosed, dtlIp = "192.168.0.14", dtlLaneNo = 1, dtlType = 1),
        )

        entityManager.persistAndFlush(sample(analTp = "STA")) // 정상 상태도 err_type이 3이다 — 제외돼야 함
        val fire = entityManager.persistAndFlush(sample(analTp = "EVT").apply { descGateStatus07 = "FIRE ALARM"; analDate = "202608141000" })
        val power = entityManager.persistAndFlush(sample(analTp = "STA").apply { analDataObjectCode = "4E" })
        val sensor = entityManager.persistAndFlush(sample(analTp = "PLM").apply { analDate = "202608140500" })
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET has_error_event = TRUE WHERE anal_id = ${sensor.analId}")
            .executeUpdate()
        entityManager.persistAndFlush(sample(analTp = "EVT").apply { descGateStatus07 = "FIRE ALARM"; errType = 0 })
        // 사용을 끈 장치·그룹·위치와 등록하지 않은 장치 — 제외돼야 함
        entityManager.persistAndFlush(sample(analTp = "EVT", dtlIp = "192.168.0.13").apply { descGateStatus07 = "FIRE ALARM" })
        entityManager.persistAndFlush(sample(analTp = "EVT", dtlIp = "192.168.0.14").apply { descGateStatus07 = "FIRE ALARM" })
        entityManager.persistAndFlush(sample(analTp = "EVT", dtlIp = "192.168.0.11").apply { descGateStatus07 = "FIRE ALARM" })
        entityManager.persistAndFlush(sample(analTp = "EVT", dtlIp = "192.168.0.12").apply { descGateStatus07 = "FIRE ALARM" })
        entityManager.clear()

        val day = LocalDate.of(2026, 8, 14)
        val filter = EventSearchFilter(faultOnly = true, resolveYn = "N", fromDate = day, toDate = day)
        val result = repository.findAll(filter.toSpecification(), PageRequest.of(0, 10, filter.sort))

        assertEquals(listOf(fire.analId, sensor.analId, power.analId), result.content.map { it.analId })
        assertEquals(
            repository.findOpenFaults("202608140000", false, emptyList(), PageRequest.of(0, 10)).map { it.analId },
            result.content.map { it.analId },
        )
    }

    @Test
    fun `장애만 볼 때의 위치와 그룹은 게이트의 현재 소속으로 고른다`() {
        // 지도 마커는 현재 그룹으로 센다. 기록 당시 그룹으로 고르면 마커를 눌렀을 때 건수가 다르다.
        val location = entityManager.persistAndFlush(GateLocation(locName = "본관"))
        val old = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층"))
        val current = entityManager.persistAndFlush(GateGroup(location = location, grpName = "2층"))
        entityManager.persistAndFlush(
            GateDetail(location = location, group = current, dtlIp = "192.168.0.10", dtlLaneNo = 1, dtlType = 1),
        )
        entityManager.persistAndFlush(
            sample(analTp = "EVT", locId = location.locId, grpId = old.grpId).apply { descGateStatus07 = "FIRE ALARM" },
        )
        entityManager.clear()

        val day = LocalDate.of(2026, 8, 14)
        fun count(grpId: Long?, faultOnly: Boolean) = repository.findAll(
            EventSearchFilter(location.locId, grpId, fromDate = day, toDate = day, faultOnly = faultOnly).toSpecification(),
            PageRequest.of(0, 10),
        ).totalElements

        assertEquals(listOf(1L, 0L), listOf(count(current.grpId, true), count(old.grpId, true)))
        // 전체 이력은 전처럼 기록 당시의 소속으로 고른다.
        assertEquals(listOf(0L, 1L), listOf(count(current.grpId, false), count(old.grpId, false)))
    }

    @Test
    fun `resolveYn을 지정하면 해결 상태가 일치하는 행만 조회된다`() {
        val unresolved = entityManager.persistAndFlush(sample(analTp = "PLM", resolveYn = "N"))
        entityManager.persistAndFlush(sample(analTp = "PLM", resolveYn = "Y"))
        entityManager.clear()

        val filter = EventSearchFilter(
            resolveYn = "N",
            fromDate = LocalDate.of(2026, 8, 14),
            toDate = LocalDate.of(2026, 8, 14),
        )
        val result = repository.findAll(filter.toSpecification(), PageRequest.of(0, 10, Sort.by("analId")))

        assertEquals(1, result.totalElements)
        assertEquals(unresolved.analId, result.content.single().analId)
    }
}
