package kr.co.securance.secuhub.web.realtime

import tools.jackson.databind.ObjectMapper
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.web.common.GateKey
import kr.co.securance.secuhub.web.dashboard.DashboardService
import kr.co.securance.secuhub.web.dashboard.HostStatus
import kr.co.securance.secuhub.web.dashboard.SystemStatus
import kr.co.securance.secuhub.web.dashboard.SystemStatusService
import kr.co.securance.secuhub.web.dashboard.DashboardSummary
import kr.co.securance.secuhub.web.dashboard.DashboardView
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Kotlin non-null 파라미터에 [org.mockito.Mockito.any]를 직접 쓰면 NPE가 나는 문제를 우회하는
 * 표준 헬퍼([kr.co.securance.secuhub.server.db.OprStatusPersisterTest]와 동일한 패턴).
 */
private fun <T> anyKt(): T {
    org.mockito.Mockito.any<T>()
    @Suppress("UNCHECKED_CAST")
    return null as T
}

/**
 * [DashboardWebSocketHandler.sendToUsers]로 실제 전달된 JSON 페이로드를 [into]에 기록한다.
 *
 * `ArgumentCaptor`(`captor.capture()`)는 Java가 반환하는 platform 타입 값이 Kotlin이 엄격히
 * non-null로 선언한 [DashboardWebSocketHandler.sendToUsers]의 `json: String` 파라미터로 흘러들어가는
 * 경계에서 Kotlin 컴파일러가 삽입하는 null 체크에 걸려 NPE가 난다 — `Mockito.any()`를 감싸는
 * [anyKt]와 달리 캡처는 이 우회로 해결되지 않았다([GateConnectionRegistryImplTest.recordUpsertCalls]와
 * 동일한 이유로 doAnswer 기반 기록 방식으로 대체).
 */
private fun recordBroadcasts(handler: DashboardWebSocketHandler, into: MutableList<String>) {
    doAnswer { invocation ->
        into += invocation.getArgument<String>(1)
        null
    }.`when`(handler).sendToUsers(anyKt(), anyKt())
}

/**
 * [DashboardPushService] 검증 — 코드 리뷰 지적 A-2(2026-08-20) 회귀 테스트 중심.
 *
 * [DashboardPushService.pushSummary]는 구독자가 하나도 없으면 무거운 대시보드 조회(내부 쿼리 5개)
 * 자체를 건너뛰어야 한다 — 2026-08-14 소켓 타임아웃 장애를 만든 것과 같은 "아무도 안 보는데 계속
 * DB를 훑는" 부하 패턴을 재현하지 않는지가 핵심이다. `pushNewAlerts`의 기준선 초기화/전진 로직도
 * 과거 실제 장애(컬럼 오참조 `anal_type` vs `anal_tp`, 2026-08-14 `/codex:adversarial-review`
 * 지적 — 실시간 알림이 통째로 죽고 소켓 타임아웃까지 유발)를 낸 적이 있어 함께 검증한다.
 */
class DashboardPushServiceTest {

    private fun systemStatus(): SystemStatusService = org.mockito.Mockito.mock(SystemStatusService::class.java).also {
        org.mockito.Mockito.`when`(it.load()).thenReturn(SystemStatus(1, 5, HostStatus(null, null, null)))
    }

    private fun analysis(analId: Long, dtlIp: String = "192.168.0.10", fireAlarm: String = "") =
        DataReceiveAnalysis(
            analId = analId,
            analTp = "B",
            analDate = "202608201200",
            rcvDate = "202608201200",
            dtlIp = dtlIp,
            dtlLaneNo = 1,
            errType = 3,
        ).apply { descGateStatus07 = fireAlarm } // descFireAlarm 위임 대상(DataReceiveAnalysis.kt 참고).

    @Test
    fun `구독자가 없으면 대시보드 요약 조회 자체를 건너뛴다`() {
        val dashboardService = mock(DashboardService::class.java)
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        `when`(webSocketHandler.hasSessions()).thenReturn(false)

        val service = DashboardPushService(dashboardService, analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus())
        service.pushSummary()

        verify(dashboardService, never()).loadDashboard()
        verify(webSocketHandler, never()).sendToUsers(anyKt(), anyKt())
    }

    @Test
    fun `구독자가 있으면 대시보드 요약을 조회해 브로드캐스트한다`() {
        val dashboardService = mock(DashboardService::class.java)
        `when`(dashboardService.loadDashboard()).thenReturn(
            DashboardView(
                summary = DashboardSummary(onlineGateCount = 1, offlineGateCount = 0, unresolvedErrorCount = 0, todayTrafficCount = 0),
                recentErrors = emptyList(),
            ),
        )
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        `when`(webSocketHandler.hasSessions()).thenReturn(true)
        `when`(webSocketHandler.connectedUsers()).thenReturn(setOf<String?>(null))

        val service = DashboardPushService(dashboardService, analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus())
        service.pushSummary()

        verify(dashboardService).loadDashboard()
        verify(webSocketHandler).sendToUsers(anyKt(), anyKt())
    }

    @Test
    fun `권한 범위가 같은 사용자는 요약을 한 번만 계산해 함께 보낸다`() {
        val lanes = setOf("192.168.0.10" to 1)
        val dashboardService = mock(DashboardService::class.java)
        val view = DashboardView(DashboardSummary(1, 0, 0, 0), emptyList())
        `when`(dashboardService.loadDashboard(null)).thenReturn(view)
        `when`(dashboardService.loadDashboard(lanes)).thenReturn(view)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        `when`(webSocketHandler.hasSessions()).thenReturn(true)
        `when`(webSocketHandler.connectedUsers()).thenReturn(setOf("admin", "limited1", "limited2"))
        val scopeProvider = mock(AccessScopeProvider::class.java)
        `when`(scopeProvider.allowedLanesOf("admin")).thenReturn(null)
        `when`(scopeProvider.allowedLanesOf("limited1")).thenReturn(lanes)
        `when`(scopeProvider.allowedLanesOf("limited2")).thenReturn(lanes.toSet())
        val sent = mutableListOf<Set<String?>>()
        doAnswer { sent += it.getArgument<Set<String?>>(0); null }.`when`(webSocketHandler).sendToUsers(anyKt(), anyKt())

        DashboardPushService(
            dashboardService, mock(DataReceiveAnalysisRepository::class.java), webSocketHandler, ObjectMapper(), scopeProvider, systemStatus(),
        ).pushSummary()

        assertEquals(setOf(setOf<String?>("admin"), setOf<String?>("limited1", "limited2")), sent.toSet())
        verify(dashboardService, times(1)).loadDashboard(lanes)
    }

    @Test
    fun `최초 폴링은 팝업 없이 최신 anal_id로 기준선만 맞춘다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(42L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)

        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts()

        verify(webSocketHandler, never()).sendToUsers(anyKt(), anyKt())
        verify(analysisRepository, never()).findNewUnresolvedErrors(anyLong(), anyKt())
    }

    @Test
    fun `기준선 이후 신규 오류는 팝업으로 브로드캐스트되고 기준선이 전진한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(10L, 11L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts() // 기준선을 10으로 초기화.

        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt()))
            .thenReturn(listOf(analysis(analId = 11L, fireAlarm = "화재 감지")))

        service.pushNewAlerts() // 구독자 유무와 무관하게 기준선은 계속 전진해야 한다(A-2).

        verify(webSocketHandler).sendToUsers(anyKt(), anyKt())

        // 기준선은 네 폴링 늦게 11로 전진한다. 그사이 11번이 다시 읽혀도 두 번 알리지 않는다.
        repeat(4) { service.pushNewAlerts() }
        verify(webSocketHandler, times(1)).sendToUsers(anyKt(), anyKt())
        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt())).thenReturn(emptyList())
        service.pushNewAlerts()
        verify(analysisRepository).findNewUnresolvedErrors(org.mockito.ArgumentMatchers.eq(11L), anyKt())
    }

    @Test
    fun `구독자가 없어도 신규 알림 폴링은 계속되어 기준선이 밀리지 않는다`() {
        // 코드 리뷰 지적 A-2: pushSummary만 건너뛰고 pushNewAlerts는 계속 돌아야, 나중에 구독자가
        // 접속했을 때 그동안 밀린 알림이 한꺼번에 몰리지 않는다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(5L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        `when`(webSocketHandler.hasSessions()).thenReturn(false)

        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts()

        assertTrue(true) // 예외 없이 기준선 초기화가 수행되면 통과 — 위 findMaxErrorAnalId 호출이 핵심 단언.
        verify(analysisRepository).findMaxErrorAnalId()
    }

    // ── alertType FIRE/FAULT 판정 (버그 수정 2026-08-11 B2 회귀) ────────────

    @Test
    fun `descFireAlarm이 채워져 있으면 FIRE로 분류한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(0L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val broadcasts = mutableListOf<String>()
        recordBroadcasts(webSocketHandler, broadcasts)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts() // 기준선 초기화.

        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt()))
            .thenReturn(listOf(analysis(analId = 1L, fireAlarm = "화재 감지")))
        service.pushNewAlerts()

        val payload = broadcasts.single()
        assertTrue(payload.contains("\"alertType\":\"FIRE\""), "화재 경고 필드가 채워졌으면 FIRE로 분류돼야 한다: $payload")
    }

    @Test
    fun `descFireAlarm이 비어 있으면(모터 등 다른 장애) FAULT로 분류한다`() {
        // 버그 수정(2026-08-11, B2) 회귀 테스트: descFireAlarm 등은 DB 컬럼 기본값이 빈 문자열인
        // non-null String이라 `!= null` 판정은 항상 참이었다 — isNotBlank()로 판정해야 모터 장애까지
        // 전부 "화재 경고"로 잘못 표시되던 문제가 재발하지 않는다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(0L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val broadcasts = mutableListOf<String>()
        recordBroadcasts(webSocketHandler, broadcasts)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts() // 기준선 초기화.

        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt()))
            .thenReturn(listOf(analysis(analId = 1L, fireAlarm = "")))
        service.pushNewAlerts()

        val payload = broadcasts.single()
        assertTrue(payload.contains("\"alertType\":\"FAULT\""), "화재 경고가 비어 있으면 FAULT로 분류돼야 한다: $payload")
    }

    @Test
    fun `알림에 모터 장애 여부를 함께 보낸다`() {
        // 팝업의 모터 리셋은 모터를 실제로 움직이므로, 화면이 모터 장애인지 알아야 버튼을 가릴 수 있다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(0L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val broadcasts = mutableListOf<String>()
        recordBroadcasts(webSocketHandler, broadcasts)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts() // 기준선 초기화.

        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt())).thenReturn(
            listOf(
                analysis(analId = 1L).apply { descGateStatus10 = "MAIN MOTOR ERROR" },
                analysis(analId = 2L).apply { descGateStatus11 = "SUB MOTOR ERROR" },
                analysis(analId = 3L).apply { descOperation01 = "S00" },
            ),
        )
        service.pushNewAlerts()

        assertEquals(listOf(true, true, false), broadcasts.map { it.contains("\"motorFault\":true") })
    }

    // ── NEW_ALERTS_BATCH_LIMIT 상한 (밀린 알림 폭주 방지) ───────────────

    @Test
    fun `배치 한 번에 여러 건이 와도 각각 브로드캐스트하고 기준선은 그 중 최대 anal_id로 전진한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(0L, 3L)
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )
        service.pushNewAlerts() // 기준선 초기화.

        // findNewUnresolvedErrors는 최대 NEW_ALERTS_BATCH_LIMIT(200)건까지 반환할 수 있다 — 여기서는
        // 반환 자체를 3건으로 스텁해, "이 배치의 최대값"으로 기준선이 전진하는지만 확인한다(장기간
        // 다운타임 뒤 재기동 시 밀린 오류가 한꺼번에 몰리는 것을 막는 상한의 소비 측 동작).
        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt())).thenReturn(
            listOf(analysis(analId = 3L), analysis(analId = 1L), analysis(analId = 2L)), // 순서 뒤섞여도 무관해야 한다.
        )
        service.pushNewAlerts()

        verify(webSocketHandler, times(3)).sendToUsers(anyKt(), anyKt())

        // 네 폴링 뒤에는 기준선(=배치 내 최대값 3) 이후로만 조회해야 한다.
        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt())).thenReturn(emptyList())
        repeat(5) { service.pushNewAlerts() }
        verify(analysisRepository).findNewUnresolvedErrors(org.mockito.ArgumentMatchers.eq(3L), anyKt())
    }

    @Test
    fun `새 장애가 없어도 기준선은 네 폴링 전의 최신 anal_id까지 전진한다`() {
        // 기준선이 멈추면 정상 행이 쌓일수록 3초마다 훑는 범위가 끝없이 늘어난다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(10L, 500L, 600L, 700L)
        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt())).thenReturn(emptyList())
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, mock(DashboardWebSocketHandler::class.java),
            ObjectMapper(), scopeProviderOf(), systemStatus(),
        )

        repeat(7) { service.pushNewAlerts() }

        // 방금 읽은 최신 값(500)으로 바로 건너뛰면, 그보다 작은 번호로 아직 커밋 중인 장애를 놓친다.
        verify(analysisRepository, times(5)).findNewUnresolvedErrors(eq(10L), anyKt())
        verify(analysisRepository).findNewUnresolvedErrors(eq(500L), anyKt())
    }

    @Test
    fun `큰 번호의 장애를 먼저 알린 뒤 늦게 커밋된 작은 번호의 장애도 알린다`() {
        // 여러 게이트가 동시에 화재를 알리면 저장이 병렬이라 번호 순서와 커밋 순서가 다를 수 있다.
        val rows = mutableListOf(analysis(12L, dtlIp = "192.168.0.12"))
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(10L, 12L)
        doAnswer { call -> rows.filter { it.analId!! > call.getArgument<Long>(0) } }
            .`when`(analysisRepository).findNewUnresolvedErrors(anyLong(), anyKt())
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val sent = mutableListOf<String>()
        recordBroadcasts(webSocketHandler, sent)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )

        // 저장은 DB 응답 제한(5초)까지 걸릴 수 있어, 12번을 읽고 세 폴링(9초) 뒤에 보이게 한다.
        repeat(5) { service.pushNewAlerts() }
        rows.add(0, analysis(11L, dtlIp = "192.168.0.11"))
        repeat(5) { service.pushNewAlerts() }

        val alerts = sent.map { ObjectMapper().readTree(it) }
        assertEquals(listOf("*.*.0.12", "*.*.0.11"), alerts.map { it.get("dtlIp").asString() })
        // 팝업의 리셋은 키로 대상을 가리킨다. 원본 IP는 어디에도 싣지 않는다.
        assertEquals(listOf("192.168.0.12", "192.168.0.11"), alerts.map { GateKey.ipOf(it.get("gateKey").asString()) })
        assertEquals(false, sent.any { "192.168" in it })
    }

    @Test
    fun `상한까지 읽은 폴링은 남은 장애를 건너뛰지 않는다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(0L, 900L)
        `when`(analysisRepository.findNewUnresolvedErrors(eq(0L), anyKt())).thenReturn(emptyList(), (1L..200L).map { analysis(it) })
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, mock(DashboardWebSocketHandler::class.java),
            ObjectMapper(), scopeProviderOf(), systemStatus(),
        )

        repeat(4) { service.pushNewAlerts() }

        verify(analysisRepository).findNewUnresolvedErrors(eq(200L), anyKt())
    }

    @Test
    fun `알림에 장치명을 함께 보낸다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(0L)
        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt()))
            .thenReturn(listOf(analysis(1L).apply { descGateName = " 정문 1번 " }))
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        val sent = mutableListOf<String>()
        recordBroadcasts(webSocketHandler, sent)
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProviderOf(), systemStatus(),
        )

        repeat(2) { service.pushNewAlerts() }

        assertEquals("정문 1번", ObjectMapper().readTree(sent.single()).get("deviceName").asString())
    }

    @Test
    fun `권한 범위 밖 레인의 알림은 제한된 사용자에게 보내지 않는다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findMaxErrorAnalId()).thenReturn(10L)
        `when`(analysisRepository.findNewUnresolvedErrors(anyLong(), anyKt())).thenReturn(listOf(analysis(11)))
        val webSocketHandler = mock(DashboardWebSocketHandler::class.java)
        `when`(webSocketHandler.connectedUsers()).thenReturn(setOf("limited", "other", "admin"))
        val scopeProvider = mock(AccessScopeProvider::class.java)
        `when`(scopeProvider.allowedLanesOf("limited")).thenReturn(setOf("192.168.0.10" to 1))
        `when`(scopeProvider.allowedLanesOf("other")).thenReturn(setOf("192.168.0.99" to 1))
        `when`(scopeProvider.allowedLanesOf("admin")).thenReturn(null)
        val sent = mutableListOf<String?>()
        doAnswer { invocation ->
            sent += invocation.getArgument<String?>(0)
            null
        }.`when`(webSocketHandler).sendToUser(anyKt(), anyKt())
        val service = DashboardPushService(
            mock(DashboardService::class.java), analysisRepository, webSocketHandler, ObjectMapper(), scopeProvider, systemStatus(),
        )

        service.pushNewAlerts()
        service.pushNewAlerts()

        assertEquals(setOf<String?>("limited", "admin"), sent.toSet())
        verify(webSocketHandler, never()).sendToUsers(anyKt(), anyKt())
    }
}
