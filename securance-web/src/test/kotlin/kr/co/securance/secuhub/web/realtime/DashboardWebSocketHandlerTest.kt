package kr.co.securance.secuhub.web.realtime

import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketSession
import kotlin.test.Test

class DashboardWebSocketHandlerTest {

    private val registry = org.springframework.security.core.session.SessionRegistryImpl()

    private fun session(id: String, isOpen: Boolean = true) = mock(WebSocketSession::class.java).also {
        `when`(it.id).thenReturn(id)
        `when`(it.isOpen).thenReturn(isOpen)
    }

    @Test
    fun `열린 세션에는 메시지를 보내고 세션 목록에서 제거하지 않는다`() {
        val handler = DashboardWebSocketHandler(registry)
        val open = session("open-1")
        handler.afterConnectionEstablished(open)

        handler.sendToUsers(handler.connectedUsers(), "{\"type\":\"SUMMARY\"}")

        verify(open).sendMessage(org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `이미 닫힌 세션은 전송 없이 제거되고, 두 번째 broadcast에서 다시 시도되지 않는다`() {
        val handler = DashboardWebSocketHandler(registry)
        val closed = session("closed-1", isOpen = false)
        handler.afterConnectionEstablished(closed)

        handler.sendToUsers(handler.connectedUsers(), "first")
        handler.sendToUsers(handler.connectedUsers(), "second")

        verify(closed, never()).sendMessage(org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `sendMessage가 예외를 던지는 세션은 제거되고 이후 broadcast에 영향을 주지 않는다`() {
        // KDoc 주석("전송 실패 시 그 세션은 제거한다")에 대한 회귀 방지 테스트.
        val handler = DashboardWebSocketHandler(registry)
        val failing = session("failing-1")
        `when`(failing.sendMessage(org.mockito.ArgumentMatchers.any())).thenThrow(RuntimeException("연결 끊김"))
        val healthy = session("healthy-1")

        handler.afterConnectionEstablished(failing)
        handler.afterConnectionEstablished(healthy)

        handler.sendToUsers(handler.connectedUsers(), "payload")

        verify(healthy).sendMessage(org.mockito.ArgumentMatchers.any())
        // 두 번째 broadcast에서는 failing 세션이 이미 제거되어 healthy에게만 한 번 더 전송된다.
        handler.sendToUsers(handler.connectedUsers(), "payload2")
        verify(failing, org.mockito.Mockito.times(1)).sendMessage(org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `afterConnectionClosed로 제거된 세션은 broadcast 대상에서 빠진다`() {
        val handler = DashboardWebSocketHandler(registry)
        val session = session("gone-1")
        handler.afterConnectionEstablished(session)
        handler.afterConnectionClosed(session, CloseStatus.NORMAL)

        handler.sendToUsers(handler.connectedUsers(), "payload")

        verify(session, never()).sendMessage(org.mockito.ArgumentMatchers.any())
    }

    // ── hasSessions (코드 리뷰 지적 A-2) ────────────────────────────

    @Test
    fun `연결된 세션이 없으면 hasSessions는 false다`() {
        val handler = DashboardWebSocketHandler(registry)
        kotlin.test.assertFalse(handler.hasSessions())
    }

    @Test
    fun `세션이 연결되면 hasSessions는 true, 모두 끊기면 다시 false다`() {
        val handler = DashboardWebSocketHandler(registry)
        val session = session("s-1")

        handler.afterConnectionEstablished(session)
        kotlin.test.assertTrue(handler.hasSessions())

        handler.afterConnectionClosed(session, CloseStatus.NORMAL)
        kotlin.test.assertFalse(handler.hasSessions())
    }

    @Test
    fun `로그인 세션이 만료되면 열려 있던 WebSocket을 끊고 더 보내지 않는다`() {
        val handler = DashboardWebSocketHandler(registry)
        val revoked = session("ws-1")
        `when`(revoked.attributes).thenReturn(mutableMapOf<String, Any>("HTTP.SESSION.ID" to "http-1"))
        registry.registerNewSession("http-1", "kim")
        handler.afterConnectionEstablished(revoked)

        registry.getSessionInformation("http-1")!!.expireNow()
        handler.sendToUsers(handler.connectedUsers(), "payload")

        verify(revoked, never()).sendMessage(org.mockito.ArgumentMatchers.any())
        verify(revoked).close(CloseStatus.POLICY_VIOLATION)
        kotlin.test.assertFalse(handler.hasSessions())
    }

    @Test
    fun `로그인한 사용자의 세션 ID가 목록에서 사라지면 열려 있던 WebSocket을 끊는다`() {
        // 비밀번호를 바꾸면 세션 ID가 바뀐다. 옛 ID로 연 연결을 남기면 뒤에 그 계정을 막아도 끊을 수 없다.
        val handler = DashboardWebSocketHandler(registry)
        val stale = session("ws-1")
        `when`(stale.attributes).thenReturn(mutableMapOf<String, Any>("HTTP.SESSION.ID" to "http-old"))
        `when`(stale.principal).thenReturn(java.security.Principal { "kim" })
        handler.afterConnectionEstablished(stale)

        handler.sendToUsers(handler.connectedUsers(), "payload")

        verify(stale, never()).sendMessage(org.mockito.ArgumentMatchers.any())
        verify(stale).close(CloseStatus.POLICY_VIOLATION)
    }

    @Test
    fun `로그인 없이 붙은 세션은 목록에 없어도 끊지 않는다`() {
        val handler = DashboardWebSocketHandler(registry)
        val anonymous = session("ws-1")
        `when`(anonymous.attributes).thenReturn(mutableMapOf<String, Any>("HTTP.SESSION.ID" to "http-1"))
        handler.afterConnectionEstablished(anonymous)

        handler.sendToUsers(handler.connectedUsers(), "payload")

        verify(anonymous).sendMessage(org.mockito.ArgumentMatchers.any())
    }

    @Test
    fun `전송에 실패한 세션은 닫아서 화면이 바로 다시 연결하게 한다`() {
        val handler = DashboardWebSocketHandler(registry)
        val failing = session("failing-1")
        `when`(failing.sendMessage(org.mockito.ArgumentMatchers.any())).thenThrow(RuntimeException("전송 실패"))
        handler.afterConnectionEstablished(failing)

        handler.sendToUsers(handler.connectedUsers(), "payload")

        verify(failing).close(CloseStatus.SESSION_NOT_RELIABLE)
    }
}
