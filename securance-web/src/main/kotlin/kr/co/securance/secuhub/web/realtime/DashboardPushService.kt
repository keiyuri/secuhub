package kr.co.securance.secuhub.web.realtime

import tools.jackson.databind.ObjectMapper
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.web.dashboard.DashboardService
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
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
 * [pushSummary]는 대시보드 요약 조회(내부적으로 쿼리 5개)를 5초마다 무조건 실행했다 — 연결된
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
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // 시작 시점 이후 새로 생긴 오류만 팝업으로 띄운다 — 시작 전부터 있던 미해결 오류까지 전부
    // 팝업으로 쏟아내면(대시보드 위젯에는 이미 나와 있는데도) 첫 접속자가 알림 폭탄을 맞는다.
    private val lastSeenAnalId = AtomicLong(-1)

    @Scheduled(fixedDelay = SUMMARY_INTERVAL_MS)
    fun pushSummary() {
        if (!webSocketHandler.hasSessions()) return
        runCatching {
            val lanesByUser = lanesByUser()
            if (lanesByUser.values.all { it == null }) {
                webSocketHandler.sendToUsers(lanesByUser.keys, summaryJson(null))
            } else {
                lanesByUser.forEach { (user, lanes) -> webSocketHandler.sendToUser(user, summaryJson(lanes)) }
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
            val newErrors = analysisRepository.findNewUnresolvedErrors(baselineId, PageRequest.of(0, NEW_ALERTS_BATCH_LIMIT))
            if (newErrors.isEmpty()) return@runCatching

            val lanesByUser = lanesByUser()
            newErrors.forEach { error ->
                val payload = mapOf(
                    "type" to "ALERT",
                    // 버그 수정(2026-08-11, B2): descFireAlarm 등은 DB 컬럼 기본값이 빈 문자열인
                    // non-null String이라 `!= null`은 항상 참이었다 — 실제 내용 유무는 isNotBlank()로
                    // 판정해야 한다. 이 오류로 모터 장애까지 전부 "화재 경고"로 표시되고 있었다.
                    "alertType" to if (error.descFireAlarm.isNotBlank()) "FIRE" else "FAULT",
                    "dtlIp" to error.dtlIp,
                    // 리셋 버튼(#1/#17 팝업)이 /api/gate-control/reset 호출에 필요로 한다(2026-08-11 B3).
                    "dtlLaneNo" to error.dtlLaneNo,
                    // 팝업의 모터 리셋은 모터를 실제로 움직인다 — 모터 장애일 때만 버튼을 내놓게 한다.
                    "motorFault" to (error.descMainMotorError.isNotBlank() || error.descSlaveMotorError.isNotBlank()),
                    "description" to alertDescription(error),
                    "analDate" to error.analDate,
                )
                publishAlert(objectMapper.writeValueAsString(payload), error.dtlIp to error.dtlLaneNo, lanesByUser)
            }
            lastSeenAnalId.set(newErrors.maxOf { requireNotNull(it.analId) })
        }.onFailure { log.warn("실시간 알림 push 실패", it) }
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

    private fun summaryJson(lanes: Set<Pair<String, Int>>?): String {
        val view = dashboardService.loadDashboard(lanes)
        return objectMapper.writeValueAsString(
            mapOf("type" to "SUMMARY", "summary" to view.summary, "recentErrors" to view.recentErrors),
        )
    }

    private fun initializeBaseline() {
        // 버그 수정(2026-08-14, /codex:adversarial-review [high] 지적): 미해결(resolve_yn='N')
        // 행만 기준으로 잡으면 오류 대부분이 이미 해결 처리된 운영 DB에서 기준선이 과거에
        // 고정되고, 이후 매 폴링이 그 오래된 지점부터 전체 구간을 재스캔하게 된다 — 해결 여부와
        // 무관한 PLM/STA 스트림 전체의 최신 anal_id로 잡아야 한다(findMaxErrorAnalId KDoc 참고).
        lastSeenAnalId.set(analysisRepository.findMaxErrorAnalId() ?: 0L)
    }

    private fun alertDescription(error: DataReceiveAnalysis): String =
        // 위와 동일한 이유로 listOfNotNull은 걸러내는 게 없었다(전부 non-null) — 실제 값이 채워진
        // 항목만 고르도록 isNotBlank()로 필터링한다.
        listOf(error.descFireAlarm, error.descMainMotorError, error.descSlaveMotorError)
            .firstOrNull { it.isNotBlank() } ?: "오류 상세 미확인"

    private companion object {
        const val SUMMARY_INTERVAL_MS = 5_000L
        const val ALERT_POLL_INTERVAL_MS = 3_000L

        // 버그 수정(2026-08-14): 이 조회는 원래 웹 계층 Specification에서 파티션 키 `anal_tp`
        // 대신 이름이 비슷한 `anal_type`(레거시가 항상 'B'만 넣는 무관한 컬럼)을 잘못 참조해
        // 실제로는 한 건도 매치하지 못했다 — 자세한 경위는
        // [DataReceiveAnalysisRepository.findNewUnresolvedErrors] KDoc 참고. 장기간 다운타임 뒤
        // 재기동 시 밀린 오류가 한꺼번에 몰리는 것을 막기 위한 폴링 1회당 상한.
        const val NEW_ALERTS_BATCH_LIMIT = 200
    }
}
