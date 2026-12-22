package kr.co.securance.secuhub.web.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class UserActivityTest {

    private class MutableClock(var now: Instant = Instant.now()) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        fun advanceMinutes(minutes: Long) {
            now = now.plusSeconds(minutes * 60)
        }
    }

    private val clock = MutableClock()
    private val tracker = UserActivityTracker(30, clock)
    private val session = MockHttpSession()

    @Test
    fun `입력이 이어지면 오래 지나도 자리 비움이 아니다`() {
        tracker.reset(session)
        repeat(4) {
            clock.advanceMinutes(20)
            assertTrue(tracker.touch(session))
        }

        assertFalse(tracker.isIdle(session))
    }

    @Test
    fun `30분 동안 입력이 없으면 자리 비움이다`() {
        tracker.reset(session)
        clock.advanceMinutes(29)
        assertFalse(tracker.isIdle(session))

        clock.advanceMinutes(1)

        assertTrue(tracker.isIdle(session))
    }

    @Test
    fun `자리를 비운 뒤의 입력으로는 풀리지 않고 다시 로그인해야 풀린다`() {
        tracker.reset(session)
        clock.advanceMinutes(31)

        assertFalse(tracker.touch(session))
        assertTrue(tracker.isIdle(session))

        tracker.reset(session)
        assertFalse(tracker.isIdle(session))
    }

    @Test
    fun `기록이 없는 세션은 만들어진 시각부터 센다`() {
        clock.advanceMinutes(31)

        assertTrue(tracker.isIdle(session))
    }

    @Test
    fun `0분이면 자리 비움을 판단하지 않는다`() {
        val disabled = UserActivityTracker(0, clock)
        clock.advanceMinutes(10_000)

        assertFalse(disabled.isIdle(session))
    }

    private fun request(method: String, uri: String) =
        MockHttpServletRequest(method, uri).apply { setSession(this@UserActivityTest.session) }

    private fun preHandle(request: MockHttpServletRequest, response: MockHttpServletResponse) =
        GateControlIdleInterceptor(tracker, ObjectMapper()).preHandle(request, response, Any())

    private fun leaveDesk() {
        tracker.reset(session)
        clock.advanceMinutes(31)
    }

    @Test
    fun `자리를 비운 세션의 API 명령은 401로 거부하고 로그인이 필요하다고 알린다`() {
        leaveDesk()
        val response = MockHttpServletResponse()

        assertFalse(preHandle(request("POST", "/api/gate-control/command"), response))

        assertEquals(401, response.status)
        assertTrue(response.contentAsString.contains("\"loginRequired\":true"))
    }

    @Test
    fun `자리를 비운 세션의 화면 제출은 원래 화면으로 돌려보낸다`() {
        leaveDesk()
        val response = MockHttpServletResponse()
        val request = request("POST", "/gates/reset/execute")
        request.addHeader("Referer", "https://evil.example.com/gates/reset")

        assertFalse(preHandle(request, response))

        assertEquals("/gates/reset?idleLogin=1", response.redirectedUrl)
    }

    @Test
    fun `조회 요청은 자리를 비워도 통과한다`() {
        leaveDesk()

        assertTrue(preHandle(request("GET", "/gates/details/1/mode"), MockHttpServletResponse()))
    }

    @Test
    fun `자리를 지킨 세션의 명령은 통과한다`() {
        tracker.reset(session)
        clock.advanceMinutes(10)

        assertTrue(preHandle(request("POST", "/api/gate-control/command"), MockHttpServletResponse()))
    }

    @Test
    fun `입력 알림 응답은 다시 로그인해야 하는지 알려준다`() {
        val controller = UserActivityController(tracker)
        tracker.reset(session)
        assertEquals(false, controller.activity(session)["loginRequired"])

        clock.advanceMinutes(31)

        assertEquals(true, controller.activity(session)["loginRequired"])
    }
}
