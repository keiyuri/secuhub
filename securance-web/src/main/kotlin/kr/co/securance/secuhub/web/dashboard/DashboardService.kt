package kr.co.securance.secuhub.web.dashboard

import kr.co.securance.secuhub.common.util.IpMaskingUtil
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DashboardLane
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.LaneEventCount
import kr.co.securance.secuhub.domain.repository.LaneFaultCount
import kr.co.securance.secuhub.domain.repository.LanePassageCount
import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 대시보드 위젯 데이터 조회 서비스. 판정 기준은 GateControl·SecurePro 모니터링 화면과 같다.
 *
 * 집계는 레인별로 한 번 읽어 두고([TtlCache]) 사용자마다 권한 범위로 거른다. 목록은 건수 제한 때문에
 * 읽은 뒤에 거를 수 없어 범위마다 조회한다. 한 부분을 읽지 못해도 나머지는 보여 주며, 읽지 못한 값은
 * null로 남긴다 — 0이나 "정상"으로 보이면 안 된다.
 */
@Service
class DashboardService(
    private val detailRepository: GateDetailRepository,
    private val analysisRepository: DataReceiveAnalysisRepository,
    private val oprStatusRepository: OprStatusRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val deviceCache = TtlCache("장치 상태", TTL, clock) { detailRepository.findDashboardLanes() }
    private val passageCache = TtlCache("통행 인원", TTL, clock) {
        val today = LocalDate.now(clock).format(DAY)
        oprStatusRepository.sumCountsByLane("${today}0000", "${today}2359")
    }
    private val faultCache = TtlCache("장애 통계", TTL, clock) { analysisRepository.countFaultsByLane(sinceDate()) }
    private val eventCache = TtlCache("이벤트 통계", EVENT_STATS_TTL, clock) { analysisRepository.countEventsByLane(sinceDate()) }

    /** @param lanes 접근 가능한 `(dtl_ip, dtl_lane_no)`. null이면 제한 없음. */
    fun loadDashboard(lanes: Set<Pair<String, Int>>? = null): DashboardView {
        fun visible(ip: String, lane: Int) = lanes == null || (ip to lane) in lanes

        val devices = deviceCache.get()?.filter { visible(it.dtlIp, it.dtlLaneNo) }
        val passages = passageCache.get()?.filter { visible(it.dtlIp, it.dtlLaneNo) }
        val faultStats = faultCache.get()?.filter { visible(it.dtlIp, it.dtlLaneNo) }?.let(::faultStats)
        val eventStats = eventCache.get()?.filter { visible(it.dtlIp, it.dtlLaneNo) }?.let(::eventStats)

        val summary = summary(devices, passages, faultStats)
        val names = devices.orEmpty().associate { (it.dtlIp to it.dtlLaneNo) to it.dtlName.orEmpty().trim() }
        return DashboardView(
            summary = summary,
            recentErrors = read("미해결 장애 목록", lanes, OPEN_FAULT_LIMIT, analysisRepository::findOpenFaults)
                ?.map { toRow(it, names) },
            banner = banner(summary, faultStats),
            faultStats = faultStats,
            eventStats = eventStats,
            activities = read("최근 장애·이벤트 목록", lanes, ACTIVITY_LIMIT, analysisRepository::findActivities)
                ?.map { toRow(it, names) },
        )
    }

    private fun sinceDate() = LocalDate.now(clock).minusDays(PERIOD_DAYS).format(DAY) + "0000"

    private fun read(
        name: String,
        lanes: Set<Pair<String, Int>>?,
        limit: Int,
        query: (String, Boolean, Collection<String>, PageRequest) -> List<DataReceiveAnalysis>,
    ): List<DataReceiveAnalysis>? {
        if (lanes != null && lanes.isEmpty()) return emptyList()
        val keys = lanes.orEmpty().map { (ip, lane) -> "$ip/$lane" }
        return runCatching { query(sinceDate(), lanes != null, keys, PageRequest.of(0, limit)) }
            .onFailure { log.warn("대시보드 {} 조회 실패", name, it) }
            .getOrNull()
    }

    private fun summary(devices: List<DashboardLane>?, passages: List<LanePassageCount>?, faults: List<FaultStat>?) =
        DashboardSummary(
            totalGateCount = devices?.size?.toLong(),
            onlineGateCount = devices?.count { it.state == "Y" }?.toLong(),
            offlineGateCount = devices?.count { it.state == "N" }?.toLong(),
            unknownGateCount = devices?.count { it.state != "Y" && it.state != "N" }?.toLong(),
            unresolvedErrorCount = faults?.sumOf { it.unresolved },
            todayTrafficCount = passages?.sumOf { it.userCount },
            people = passages?.let { rows -> PeopleCount(rows.sumOf { it.inCount }, rows.sumOf { it.outCount }) },
        )

    private fun faultStats(rows: List<LaneFaultCount>): List<FaultStat> {
        val byType = rows.groupBy { it.faultType }
        return FaultType.entries.map { type ->
            val matched = byType[type.code].orEmpty()
            FaultStat(type.code, type.label, matched.sumOf { it.total }, matched.sumOf { it.resolved })
        }
    }

    private fun eventStats(rows: List<LaneEventCount>): List<EventStat> = EventType.entries.map { type ->
        EventStat(
            type.code,
            type.label,
            rows.sumOf {
                when (type) {
                    EventType.BACK_RUSH -> it.c01
                    EventType.TAILING -> it.c02
                    EventType.LONG_STAY -> it.c03
                    EventType.ANTI_PASS -> it.c04
                    EventType.REMOCON -> it.c06
                    EventType.FIRE -> it.c07
                    EventType.POWER_RESET -> it.c08
                    EventType.EMERGENCY -> it.c12
                }
            },
        )
    }

    /** 위치 배치도의 그룹 마커와 같은 순서(장애 > 미연결 > 정상)로 정한다. */
    private fun banner(summary: DashboardSummary, faults: List<FaultStat>?): DashboardBanner {
        val offline = summary.offlineGateCount ?: 0
        val unknown = summary.unknownGateCount ?: 0
        val open = summary.unresolvedErrorCount ?: 0
        val fires = faults.orEmpty().firstOrNull { it.code == FaultType.FIRE.code }?.unresolved ?: 0
        val problems = buildList {
            if (open > 0) add("미해결 장애 ${open}건" + if (fires > 0) "(화재 ${fires}건)" else "")
            if (offline > 0) add("미연결 ${offline}대")
            if (unknown > 0) add("연결 확인 불가 ${unknown}대")
            if (summary.totalGateCount == null) add("장치 상태를 읽지 못했습니다")
            if (faults == null) add("장애 통계를 읽지 못했습니다")
        }
        val level = when {
            open > 0 -> BannerLevel.CRIT
            summary.totalGateCount == null || faults == null -> BannerLevel.UNKNOWN
            summary.totalGateCount == 0L -> return DashboardBanner(BannerLevel.UNKNOWN, "표시할 장치가 없습니다")
            offline + unknown > 0 -> BannerLevel.WARN
            else -> return DashboardBanner(BannerLevel.OK, "장치 ${summary.totalGateCount}대가 모두 연결되어 있고 미해결 장애가 없습니다")
        }
        return DashboardBanner(level, problems.joinToString(" · "))
    }

    private fun toRow(row: DataReceiveAnalysis, names: Map<Pair<String, Int>, String>): ActivityRow {
        val fault = FaultType.isFault(row)
        val events = EventType.of(row).joinToString(", ") { it.label }
        return ActivityRow(
            dtlIp = IpMaskingUtil.display(row.dtlIp),
            dtlLaneNo = row.dtlLaneNo,
            // 분석을 끈 장치는 장치 목록에 없다. 팝업처럼 분석 행에 남은 이름을 쓴다.
            deviceName = names[row.dtlIp to row.dtlLaneNo].orEmpty().ifEmpty { textOf(row.descGateName) },
            occurredAt = formatDate(row.analDate),
            fault = fault,
            typeName = if (fault) FaultType.of(row).label else events,
            description = if (fault) FaultType.describe(row) else events,
            resolved = row.resolveYn == "Y",
        )
    }

    /** `yyyyMMddHHmm...`을 읽기 쉽게 바꾼다. 형식이 다르면 원래 값을 그대로 둔다. */
    private fun formatDate(value: String): String =
        if (value.length < 12 || !value.all(Char::isDigit)) value
        else "${value.substring(0, 4)}-${value.substring(4, 6)}-${value.substring(6, 8)} ${value.substring(8, 10)}:${value.substring(10, 12)}"

    companion object {
        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

        /** 위치 배치도(`LocationStatusService`)와 같은 기간. */
        const val PERIOD_DAYS = 7L
        private const val OPEN_FAULT_LIMIT = 8
        private const val ACTIVITY_LIMIT = 50

        // push 주기(5초)보다 짧게 두어 push마다 새 값을 읽되, 같은 주기의 여러 범위는 한 번만 읽는다.
        // 배너와 미해결 건수도 이 통계에서 나오므로 통계만 더 길게 두면 새 장애가 배너에 늦게 나온다.
        private val TTL: Duration = Duration.ofSeconds(3)

        // 조회 중 가장 무겁고(7일치 약 9만 행에서 0.45초) 배너에는 쓰이지 않는 누계라 덜 자주 읽는다.
        private val EVENT_STATS_TTL: Duration = Duration.ofSeconds(30)
    }
}
