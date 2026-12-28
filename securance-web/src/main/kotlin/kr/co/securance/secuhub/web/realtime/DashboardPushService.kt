package kr.co.securance.secuhub.web.realtime

import tools.jackson.databind.ObjectMapper
import kr.co.securance.secuhub.common.util.IpMaskingUtil
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.web.common.GateKey
import kr.co.securance.secuhub.web.dashboard.DashboardService
import kr.co.securance.secuhub.web.dashboard.FaultType
import kr.co.securance.secuhub.web.dashboard.SystemStatus
import kr.co.securance.secuhub.web.dashboard.SystemStatusService
import kr.co.securance.secuhub.web.dashboard.textOf
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong

/**
 * #18 대시보드 실시간화 + #1 GateControl(장애 알림 팝업) + #17 Warning(화재 경고 팝업)의 공통
 * push 엔진. 계획서 4절 확정 결정("WebSocket + 폴링")에 따라 DB를 주기적으로 다시 읽어 변화를
 * 감지하고, [DashboardWebSocketHandler]로 브로드캐스트한다.
 *
 * 레거시는 게이트가 UDP로 직접 쏘는 상태 변화를 즉시 받았지만(계획서 3.1절), 여기서는 그 대신
 * "N초마다 DB를 다시 읽어 이전과 달라진 부분만 보낸다"는 더 단순한 모델을 쓴다 — `securance-web`이
 * `securance-server`(커넥션 액터)에 의존하지 않는 모듈 경계를 지키기 위한 의도적 절충이다.
 *
 * ## 구독자 없을 때의 폴링 (코드 리뷰 지적 A-2, 2026-08-20)
 * [pushSummary]는 대시보드 요약 조회(여러 쿼리)를 5초마다 무조건 실행했다 — 연결된
 * WebSocket 클라이언트가 0명이어도 마찬가지였다. 2026-08-14 소켓 타임아웃 장애를 만든 것과 같은
 * 부하 패턴이라, [DashboardWebSocketHandler.hasSessions]가 false면 그 무거운 조회 자체를
 * 건너뛴다. [pushNewAlerts]는 그대로 둔다 — `lastSeenAnalId` 기준선을 계속 전진시켜야, 구독자가
 * 나중에 접속했을 때 그동안 밀린 알림이 한꺼번에 몰리지 않는다(조회는 [NEW_ALERTS_BATCH_LIMIT]로
 * 이미 상한이 있어 상대적으로 가볍다).
 */
@Service
class DashboardPushService(
    private val dashboardService: DashboardService,
    private val analysisRepository: DataReceiveAnalysisRepository,
    private val webSocketHandler: DashboardWebSocketHandler,
    // Spring Boot 4.1부터 기본 JacksonAutoConfiguration이 Jackson 3(`tools.jackson`)의
    // JsonMapper/ObjectMapper만 빈으로 등록한다 — 이전에 Jackson 2(`com.fasterxml.jackson`)
    // ObjectMapper로 선언했을 때는 해당 타입의 빈이 없어 컨텍스트 기동 자체가 실패했다
    // (SecuranceApplicationTests가 잡아낸 문제, Opus 리뷰의 "컨텍스트 로드 테스트 부재" 지적).
    private val objectMapper: ObjectMapper,
    private val scopeProvider: AccessScopeProvider,
    private val systemStatusService: SystemStatusService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 시작 시점 이후 새로 생긴 오류만 팝업으로 띄운다 — 시작 전부터 있던 미해결 오류까지 전부
    // 팝업으로 쏟아내면(대시보드 위젯에는 이미 나와 있는데도) 첫 접속자가 알림 폭탄을 맞는다.
    private val lastSeenAnalId = AtomicLong(-1)

    /** 최근 폴링마다 읽은 최신 anal_id(오래된 것부터 [SETTLE_POLLS]개까지). [pushNewAlerts]에서만 읽고 쓴다. */
    private val recentNewestAnalIds = ConcurrentLinkedDeque<Long>()

    /** 이미 알렸지만 아직 기준선 뒤에 있어 다시 읽히는 anal_id. */
    private val alertedAnalIds = ConcurrentHashMap.newKeySet<Long>()

    @Scheduled(fixedDelay = SUMMARY_INTERVAL_MS)
    fun pushSummary() {
        if (!webSocketHandler.hasSessions()) return
        runCatching {
            // 권한 범위가 같은 사용자는 한 번만 계산해 함께 보낸다.
            val system = systemStatusService.load()
            lanesByUser().entries.groupBy({ it.value }, { it.key }).forEach { (lanes, users) ->
                webSocketHandler.sendToUsers(users.toSet(), summaryJson(lanes, system))
            }
        }.onFailure { log.warn("대시보드 요약 push 실패", it) }
    }

    @Scheduled(fixedDelay = ALERT_POLL_INTERVAL_MS)
    fun pushNewAlerts() {
        runCatching {
            val baselineId = lastSeenAnalId.get()
            if (baselineId < 0) {
                // 최초 1회는 팝업을 쏘지 않고 현재 최대 analId로 기준선만 맞춘다.
                initializeBaseline()
                return@runCatching
            }
            val newestId = analysisRepository.findMaxErrorAnalId() ?: 0L
            val unresolved = analysisRepository.findNewUnresolvedErrors(baselineId, PageRequest.of(0, NEW_ALERTS_BATCH_LIMIT))
            val newErrors = unresolved.filter { it.analId !in alertedAnalIds }

            val lanesByUser = if (newErrors.isEmpty()) emptyMap() else lanesByUser()
            newErrors.forEach { error ->
                val payload = mapOf(
                    "type" to "ALERT",
                    // 버그 수정(2026-08-11, B2): descFireAlarm 등은 DB 컬럼 기본값이 빈 문자열인
                    // non-null String이라 `!= null`은 항상 참이었다 — 실제 내용 유무는 isNotBlank()로
                    // 판정해야 한다. 이 오류로 모터 장애까지 전부 "화재 경고"로 표시되고 있었다.
                    "alertType" to if (textOf(error.descFireAlarm).isNotEmpty()) "FIRE" else "FAULT",
                    "deviceName" to textOf(error.descGateName),
                    "dtlIp" to IpMaskingUtil.display(error.dtlIp),
                    "gateKey" to GateKey.of(error.dtlIp),
                    // 리셋 버튼(#1/#17 팝업)이 /api/gate-control/reset 호출에 필요로 한다(2026-08-11 B3).
                    "dtlLaneNo" to error.dtlLaneNo,
                    // 팝업의 모터 리셋은 모터를 실제로 움직인다 — 모터 장애일 때만 버튼을 내놓게 한다.
                    "motorFault" to (textOf(error.descMainMotorError) + textOf(error.descSlaveMotorError)).isNotEmpty(),
                    "description" to FaultType.describe(error),
                    "analDate" to error.analDate,
                )
                publishAlert(objectMapper.writeValueAsString(payload), error.dtlIp to error.dtlLaneNo, lanesByUser)
                alertedAnalIds += requireNotNull(error.analId)
            }
            if (unresolved.size < NEW_ALERTS_BATCH_LIMIT) {
                advanceBaseline(newestId)
            } else {
                // 뒤에 남은 장애가 있을 수 있어 읽은 데까지만 옮긴다.
                lastSeenAnalId.set(unresolved.maxOf { requireNotNull(it.analId) })
            }
            alertedAnalIds.removeIf { it <= lastSeenAnalId.get() }
        }.onFailure { log.warn("실시간 알림 push 실패", it) }
    }

    /**
     * 장애가 없는 동안에도 기준선을 옮긴다. 멈춰 두면 정상 행이 쌓일수록 폴링이 훑는 범위가 늘어나, 결국 DB
     * 응답 제한을 넘겨 팝업이 모두 멈춘다.
     *
     * 방금 읽은 [newestId]가 아니라 [SETTLE_POLLS]번 전의 값까지만 옮긴다 — 번호를 먼저 받고 나중에 커밋되는
     * 행을 건너뛰지 않기 위해서다. 그래서 알린 장애도 몇 번 더 읽히며, [alertedAnalIds]로 거른다.
     */
    private fun advanceBaseline(newestId: Long) {
        recentNewestAnalIds.addLast(newestId)
        if (recentNewestAnalIds.size <= SETTLE_POLLS) return
        val settled = recentNewestAnalIds.removeFirst()
        lastSeenAnalId.updateAndGet { maxOf(it, settled) }
    }

    /** 접속 중인 사용자별 접근 가능 레인. 값이 null이면 제한 없음. */
    private fun lanesByUser(): Map<String?, Set<Pair<String, Int>>?> =
        webSocketHandler.connectedUsers().associateWith { user -> user?.let(scopeProvider::allowedLanesOf) }

    private fun publishAlert(json: String, lane: Pair<String, Int>, lanesByUser: Map<String?, Set<Pair<String, Int>>?>) {
        if (lanesByUser.values.all { it == null }) {
            webSocketHandler.sendToUsers(lanesByUser.keys, json)
            return
        }
        lanesByUser.forEach { (user, lanes) ->
            if (lanes == null || lane in lanes) webSocketHandler.sendToUser(user, json)
        }
    }

    private fun summaryJson(lanes: Set<Pair<String, Int>>?, system: SystemStatus): String {
        val view = dashboardService.loadDashboard(lanes)
        return objectMapper.writeValueAsString(
            mapOf(
                "type" to "SUMMARY",
                "summary" to view.summary,
                "banner" to view.banner,
                "faultStats" to view.faultStats,
                "eventStats" to view.eventStats,
                "recentErrors" to view.recentErrors,
                "activities" to view.activities,
                "system" to system,
            ),
        )
    }

    private fun initializeBaseline() {
        // 버그 수정(2026-08-14, /codex:adversarial-review [high] 지적): 미해결(resolve_yn='N')
        // 행만 기준으로 잡으면 오류 대부분이 이미 해결 처리된 운영 DB에서 기준선이 과거에
        // 고정되고, 이후 매 폴링이 그 오래된 지점부터 전체 구간을 재스캔하게 된다 — 해결 여부와
        // 무관한 테이블 전체의 최신 anal_id로 잡아야 한다(findMaxErrorAnalId KDoc 참고).
        lastSeenAnalId.set(analysisRepository.findMaxErrorAnalId() ?: 0L)
    }

    private companion object {
        const val SUMMARY_INTERVAL_MS = 5_000L
        const val ALERT_POLL_INTERVAL_MS = 3_000L

        // 약 12초. 저장 한 번은 DB 응답 제한(socketTimeout 5초)을 넘기면 끊기므로 그보다 넉넉하면 된다.
        const val SETTLE_POLLS = 4

        // 버그 수정(2026-08-14): 이 조회는 원래 웹 계층 Specification에서 파티션 키 `anal_tp`
        // 대신 이름이 비슷한 `anal_type`(레거시가 항상 'B'만 넣는 무관한 컬럼)을 잘못 참조해
        // 실제로는 한 건도 매치하지 못했다 — 자세한 경위는
        // [DataReceiveAnalysisRepository.findNewUnresolvedErrors] KDoc 참고. 장기간 다운타임 뒤
        // 재기동 시 밀린 오류가 한꺼번에 몰리는 것을 막기 위한 폴링 1회당 상한.
        const val NEW_ALERTS_BATCH_LIMIT = 200
    }
}
