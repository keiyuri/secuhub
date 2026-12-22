package kr.co.securance.secuhub.web.dashboard

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import kr.co.securance.secuhub.web.security.AccessScopeSpecifications
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 대시보드 위젯 데이터 조회 서비스. `uvw_anlz_error` 등 레거시 DB 뷰를
 * 리포지토리 쿼리 + 서비스 계층으로 이식한다(계획서 4.4/5.2절).
 */
@Service
class DashboardService(
    private val netStateRepository: NetStateRepository,
    private val dataReceiveAnalysisRepository: DataReceiveAnalysisRepository,
    private val oprStatusRepository: OprStatusRepository,
) {
    private val dateKeyFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmm")
    private val dayFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

    /**
     * 대시보드 화면 1회 렌더링에 필요한 요약 통계 + 최근 오류 목록을 한 번에 묶어 반환한다.
     * (이전에는 컨트롤러가 summary()/recentUnresolvedErrors()를 각각 호출해 동일 조건의
     * 미해결 오류 조회 쿼리가 페이지 로드마다 중복 실행되었다.)
     */
    fun loadDashboard(lanes: Set<Pair<String, Int>>? = null): DashboardView {
        val sinceDate = LocalDateTime.now().minusDays(5).format(dateKeyFormatter)
        if (lanes != null) return loadScopedDashboard(sinceDate, lanes)
        val errors = recentUnresolvedErrors(sinceDate)
        val summary = DashboardSummary(
            onlineGateCount = netStateRepository.countRegisteredByDtlState("Y"),
            offlineGateCount = netStateRepository.countRegisteredByDtlState("N"),
            // 목록은 상위 8건만 보여주지만, 카운트는 별도의 COUNT 쿼리로 실제 총 건수를 센다
            // (페이지 크기로 미해결 오류 개수가 8건에 잘려 보이는 버그 방지).
            unresolvedErrorCount = dataReceiveAnalysisRepository.countRecentUnresolvedErrors(sinceDate),
            todayTrafficCount = todayTrafficCount(),
        )
        return DashboardView(summary = summary, recentErrors = errors)
    }

    /** 권한 범위가 제한된 사용자용 — 숫자와 목록 모두 [lanes]에 속한 레인만 센다. */
    private fun loadScopedDashboard(sinceDate: String, lanes: Set<Pair<String, Int>>): DashboardView {
        val states = netStateRepository.findAll().filter { (it.id.dtlIp to it.id.dtlLaneNo) in lanes }
        val spec = unresolvedErrorSince(sinceDate).and(AccessScopeSpecifications.lanes(lanes))
        val page = dataReceiveAnalysisRepository.findAll(spec, PageRequest.of(0, 8, Sort.by(Sort.Direction.DESC, "analId")))
        val today = LocalDate.now().format(dayFormatter)
        val traffic = oprStatusRepository.sumUserCountByLane("${today}0000", "${today}2359")
            .filter { ((it[0] as String) to (it[1] as Number).toInt()) in lanes }
            .sumOf { (it[2] as Number?)?.toLong() ?: 0L }
        return DashboardView(
            summary = DashboardSummary(
                onlineGateCount = states.count { it.dtlState == "Y" }.toLong(),
                offlineGateCount = states.count { it.dtlState == "N" }.toLong(),
                unresolvedErrorCount = page.totalElements,
                todayTrafficCount = traffic,
            ),
            recentErrors = page.content.map(::toRow),
        )
    }

    private fun unresolvedErrorSince(sinceDate: String) = Specification<DataReceiveAnalysis> { root, _, cb ->
        cb.and(
            cb.equal(root.get<Int>("errType"), 3),
            cb.equal(root.get<Boolean>("hasErrorEvent"), true),
            cb.equal(root.get<String>("resolveYn"), "N"),
            root.get<String>("analTp").`in`("PLM", "STA"),
            cb.greaterThanOrEqualTo(root.get("analDate"), sinceDate),
        )
    }

    /**
     * "오늘 통행량" — `tb_opr_status.opr_user_count`(분 버킷별 순증가분)의 오늘치 합계
     * (2026-08-12, B6 — [OprStatusPersister]가 이 테이블을 채우기 시작하면서 구현 가능해짐).
     *
     * `uvw_user_cnt` 뷰를 그대로 옮기지 않은 이유는 [OprStatusRepository.sumUserCountToday] 참고 —
     * 그 뷰를 참조하는 레거시 C# 코드를 찾지 못해 정확한 원본 집계식을 검증할 수 없었다.
     */
    private fun todayTrafficCount(): Long {
        val today = LocalDate.now().format(dayFormatter)
        return oprStatusRepository.sumUserCountToday("${today}0000", "${today}2359")
    }

    private fun recentUnresolvedErrors(sinceDate: String): List<GateErrorRow> =
        dataReceiveAnalysisRepository
            .findRecentUnresolvedErrors(sinceDate, PageRequest.of(0, 8))
            .map(::toRow)

    private fun toRow(anal: DataReceiveAnalysis): GateErrorRow {
        // desc_* 컬럼은 스키마상 NOT NULL DEFAULT ''이라 "값 없음"이 null이 아니라 빈
        // 문자열로 들어온다 — null 여부가 아니라 공백 여부로 판단해야 한다.
        val description = listOf(
            anal.descFireAlarm, anal.descMainMotorError, anal.descSlaveMotorError,
        ).firstOrNull { it.isNotBlank() } ?: "오류 상세 미확인"
        return GateErrorRow(
            dtlIp = anal.dtlIp,
            description = description,
            analDate = anal.analDate,
            resolveYn = anal.resolveYn,
        )
    }
}

/** [DashboardController]가 한 번의 모델 조립으로 화면에 필요한 데이터를 모두 받도록 묶은 뷰 모델. */
data class DashboardView(
    val summary: DashboardSummary,
    val recentErrors: List<GateErrorRow>,
)
