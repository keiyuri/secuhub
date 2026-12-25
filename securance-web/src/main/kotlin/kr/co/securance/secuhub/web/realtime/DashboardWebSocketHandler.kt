package kr.co.securance.secuhub.web.realtime

import org.slf4j.LoggerFactory
import org.springframework.security.core.session.SessionRegistry
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
import org.springframework.web.socket.handler.TextWebSocketHandler
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 3 실시간 대시보드(#18/#1/#17, 계획서 4절 결정: "WebSocket + 폴링")의 push 채널.
 *
 * STOMP/SockJS 없이 순정 [org.springframework.web.socket.WebSocketHandler]만 쓴다 — 클라이언트도
 * 브라우저 내장 `WebSocket` API로 붙기 때문에 `static/vendor/`에 별도 JS 라이브러리를 받아올
 * 필요가 없다. 실제 변경 감지는 이 핸들러가 아니라 [DashboardPushService]의 DB 폴링이 담당하고,
 * 이 핸들러는 "현재 연결된 세션 전체에 브로드캐스트"만 책임진다.
 *
 * ## 세션 동시 쓰기 안전성 (코드 리뷰 지적 R-4, 2026-08-20)
 * [WebSocketSession.sendMessage]는 스레드 안전하지 않다 — 지금은 `@Scheduled` 기본 태스크
 * 스케줄러 풀 크기가 1이라 [DashboardPushService.pushSummary]/[DashboardPushService.pushNewAlerts]가
 * 우연히 직렬화되어 동작할 뿐이었다. 누군가 `spring.task.scheduling.pool.size`를 올리거나
 * 스케줄러를 하나 더 추가하는 순간 같은 세션에 두 스레드가 동시에 쓰기를 시도해
 * `IllegalStateException`이 날 수 있었다. 세션을 등록할 때
 * [ConcurrentWebSocketSessionDecorator]로 감싸 큐잉을 통해 동시 호출을 안전하게 직렬화한다
 * (전송이 `sendTimeLimit`을 넘기거나 큐가 `bufferSizeLimit`을 넘으면 세션을 강제 종료한다 — 느린
 * 클라이언트 하나가 브로드캐스트 스레드를 무한정 붙잡는 것도 함께 막는다).
 */
@Component
class DashboardWebSocketHandler(
    private val sessionRegistry: SessionRegistry,
) : TextWebSocketHandler() {
    private val log = LoggerFactory.getLogger(javaClass)
    private val sessions = ConcurrentHashMap.newKeySet<WebSocketSession>()

    override fun afterConnectionEstablished(session: WebSocketSession) {
        sessions.add(ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT_BYTES))
        log.debug("대시보드 WebSocket 연결: {} (현재 {}개)", session.id, sessions.size)
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        // afterConnectionClosed는 원본 session을 넘겨주지만 sessions에는 데코레이터가 들어 있어
        // equals/hashCode가 다르면 remove가 실패한다 — ConcurrentWebSocketSessionDecorator는
        // 명시적으로 원본 세션에 위임하지 않으므로 id로 찾아 제거한다.
        sessions.removeIf { it.id == session.id }
    }

    /** 현재 연결된 세션이 하나도 없는지 — [DashboardPushService]가 구독자 없을 때 DB 폴링을 건너뛰는 데 쓴다. */
    fun hasSessions(): Boolean {
        closeRevoked()
        return sessions.isNotEmpty()
    }

    /** 연결된 세션의 사용자 ID 목록. 로그인 없이 붙은 세션은 null. */
    fun connectedUsers(): Set<String?> = sessions.mapTo(HashSet()) { it.principal?.name }

    /** [userId]의 세션에만 보낸다 — 권한 범위가 사용자마다 다를 때 쓴다. */
    fun sendToUser(userId: String?, json: String) = send(json) { it.principal?.name == userId }

    /**
     * 권한을 확인한 [userIds]의 세션에만 보낸다. 확인 뒤에 접속한 사용자가 범위를 거치지 않은 내용을 받지 않도록
     * "전체 전송"은 두지 않는다.
     */
    fun sendToUsers(userIds: Set<String?>, json: String) = send(json) { it.principal?.name in userIds }

    private fun send(json: String, target: (WebSocketSession) -> Boolean) {
        closeRevoked()
        val message = TextMessage(json)
        sessions.removeIf { session ->
            if (!session.isOpen) return@removeIf true
            if (!target(session)) return@removeIf false
            runCatching { session.sendMessage(message) }
                .onFailure {
                    log.warn("WebSocket 전송 실패, 세션 제거: {}", session.id, it)
                    // 목록에서만 빼면 연결은 열려 있어, 화면은 스스로 이상을 알아챌 때까지(30초) 알림을 받지 못한다.
                    runCatching { session.close(CloseStatus.SESSION_NOT_RELIABLE) }
                }
                .isFailure
        }
    }

    /**
     * 계정 비활성화·권한 변경·다른 곳에서의 로그인으로 만료된 HTTP 세션은 다음 요청 때까지 살아 있어,
     * 이미 열린 WebSocket은 여기서 끊어야 게이트 상태가 계속 전달되지 않는다.
     */
    private fun closeRevoked() {
        sessions.removeIf { session ->
            val httpSessionId = session.attributes[HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME] as? String
                ?: return@removeIf false
            val information = sessionRegistry.getSessionInformation(httpSessionId)
            // 로그인한 세션이 목록에 없으면 로그아웃했거나 비밀번호 변경으로 ID가 바뀐 것이다. 남겨 두면 뒤에
            // 계정을 막아도 만료 표시가 이 연결에 닿지 않는다. 로그인 없이 붙은 세션은 원래 목록에 없다.
            val revoked = if (information == null) session.principal != null else information.isExpired
            if (!revoked) return@removeIf false
            runCatching { session.close(CloseStatus.POLICY_VIOLATION) }
                .onFailure { log.warn("만료된 세션의 WebSocket 종료 실패: {}", session.id, it) }
            true
        }
    }

    private companion object {
        /** 느린 클라이언트에 대한 전송 시간 상한(ms) — 초과하면 세션을 강제 종료한다. */
        const val SEND_TIME_LIMIT_MS = 10_000
        const val BUFFER_SIZE_LIMIT_BYTES = 512 * 1024
    }
}
