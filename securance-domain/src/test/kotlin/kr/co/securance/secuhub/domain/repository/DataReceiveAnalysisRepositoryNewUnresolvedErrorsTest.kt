package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.data.domain.PageRequest
import org.springframework.test.context.TestPropertySource

/**
 * [DataReceiveAnalysisRepository.findNewUnresolvedErrors]/[DataReceiveAnalysisRepository.findMaxErrorAnalId]
 * 회귀 테스트. `DashboardPushService`(securance-web)가 3초마다 폴링하는 조회가 실수로 파티션 키
 * `anal_tp` 대신 무관한 `anal_type`(항상 'B') 컬럼을 참조했던 버그(2026-08-14,
 * `docs/작업일지.md` 참고 — 개발 DB `20260814-01.txt` 소켓 타임아웃의 근본 원인) 재발을 막는다.
 * `findMaxErrorAnalId`가 `resolve_yn`과 무관하게 최댓값을 잡아야 하는 이유(적대적 리뷰 [high]
 * 지적 — 미해결 조건까지 걸면 오류 대부분이 해결된 운영 DB에서 기준선이 과거에 고정돼 같은
 * 타임아웃이 재현될 수 있음)도 함께 검증한다.
 *
 * `has_error_event`는 실제 스키마에서 MariaDB VIRTUAL 생성 컬럼이라 엔티티가 읽기 전용
 * (`insertable=false updatable=false`)으로 매핑한다 — [GateLogRepositoryTest]와 동일한 이유로
 * `persistAndFlush` 이후 네이티브 UPDATE로 값을 채운다.
 */
@DataJpaTest
@TestPropertySource(
    properties = [
        "spring.jpa.hibernate.ddl-auto=none",
    ],
)
class DataReceiveAnalysisRepositoryNewUnresolvedErrorsTest {

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var repository: DataReceiveAnalysisRepository

    /** 등록해 사용 중인 장치의 장애만 알리므로 시험 행의 장치를 등록해 둔다. */
    @BeforeEach
    fun registerGate() {
        val location = entityManager.persistAndFlush(GateLocation(locName = "본관"))
        val group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층"))
        entityManager.persistAndFlush(
            GateDetail(location = location, group = group, dtlIp = "192.168.0.10", dtlLaneNo = 1, dtlType = 1),
        )
    }

    private fun sample(analTp: String, analType: String = "B", errType: Int = 3, resolveYn: String = "N") =
        DataReceiveAnalysis(
            analDate = "202608140000",
            analTp = analTp,
            analType = analType,
            dtlIp = "192.168.0.10",
            dtlLaneNo = 1,
            rcvDate = "202608140000",
            errType = errType,
            resolveYn = resolveYn,
        )

    /** 실제 스키마의 VIRTUAL 생성 컬럼을 흉내내 `has_error_event`를 채운다. */
    private fun markHasErrorEvent(entity: DataReceiveAnalysis) {
        entityManager.entityManager
            .createNativeQuery("UPDATE tb_data_rcv_anal SET has_error_event = TRUE WHERE anal_id = ${entity.analId}")
            .executeUpdate()
    }

    @Test
    fun `분석 유형과 관계없이 오류 표시가 있는 미해결 행을 찾는다`() {
        // 통행 이벤트와 장애가 한 패킷에 함께 오면 EVT로 분류되므로 유형으로 거르면 장애가 빠진다.
        val plm = entityManager.persistAndFlush(sample(analTp = "PLM"))
        markHasErrorEvent(plm)
        val evt = entityManager.persistAndFlush(sample(analTp = "EVT"))
        markHasErrorEvent(evt)
        entityManager.clear()

        val result = repository.findNewUnresolvedErrors(0L, PageRequest.of(0, 200))

        assertEquals(listOf(plm.analId, evt.analId), result.map { it.analId })
    }

    @Test
    fun `has_error_event가 false이거나 resolve_yn이 Y면 제외한다`() {
        entityManager.persistAndFlush(sample(analTp = "PLM")) // markHasErrorEvent 호출 안 함 → false로 유지
        val resolved = entityManager.persistAndFlush(sample(analTp = "STA", resolveYn = "Y"))
        markHasErrorEvent(resolved)
        entityManager.clear()

        val result = repository.findNewUnresolvedErrors(0L, PageRequest.of(0, 200))

        assertEquals(0, result.size)
    }

    @Test
    fun `sinceExclusive보다 큰 anal_id만 오름차순으로 반환하고 limit을 넘지 않는다`() {
        val first = entityManager.persistAndFlush(sample(analTp = "PLM"))
        markHasErrorEvent(first)
        val second = entityManager.persistAndFlush(sample(analTp = "STA"))
        markHasErrorEvent(second)
        entityManager.clear()

        val onlySecond = repository.findNewUnresolvedErrors(requireNotNull(first.analId), PageRequest.of(0, 200))
        assertEquals(listOf(second.analId), onlySecond.map { it.analId })

        val limited = repository.findNewUnresolvedErrors(0L, PageRequest.of(0, 1))
        assertEquals(listOf(first.analId), limited.map { it.analId })
    }

    @Test
    fun `findMaxErrorAnalId는 조건에 맞는 행이 없으면 null을 반환한다`() {
        assertNull(repository.findMaxErrorAnalId())
    }

    @Test
    fun `findMaxErrorAnalId는 조건에 맞는 행 중 최댓값을 반환한다`() {
        val first = entityManager.persistAndFlush(sample(analTp = "PLM"))
        markHasErrorEvent(first)
        val second = entityManager.persistAndFlush(sample(analTp = "STA"))
        markHasErrorEvent(second)
        entityManager.clear()

        assertEquals(second.analId, repository.findMaxErrorAnalId())
    }

    @Test
    fun `findMaxErrorAnalId는 이미 해결된 행도 포함해 최댓값을 반환한다`() {
        // 적대적 리뷰 [high] 지적 회귀 테스트: 운영 DB처럼 오류 대부분이 이미 해결(resolve_yn='Y')
        // 처리된 상황을 재현한다 — resolve_yn 조건을 걸면 이 최신 행을 놓치고 과거(또는 0)로
        // 기준선이 고정돼, 이후 매 폴링이 넓은 구간을 재스캔하는 문제가 재현된다.
        val resolved = entityManager.persistAndFlush(sample(analTp = "PLM", resolveYn = "Y"))
        markHasErrorEvent(resolved)
        entityManager.clear()

        assertEquals(resolved.analId, repository.findMaxErrorAnalId())
    }
}
