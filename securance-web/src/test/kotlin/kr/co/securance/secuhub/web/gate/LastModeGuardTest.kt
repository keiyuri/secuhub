package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.protocol.GateLastMode
import kr.co.securance.secuhub.server.control.GateLastModeLookup
import kr.co.securance.secuhub.server.control.GateLastModeLookup.Reading
import kr.co.securance.secuhub.web.common.GateKey
import org.junit.jupiter.api.Test
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LastModeGuardTest {
    private val lookup = mock(GateLastModeLookup::class.java)
    private val sends = mock(DataSendRepository::class.java)
    private val guard = LastModeGuard(lookup, sends)
    private val lane = "10.0.0.1" to 1
    private val other = "10.0.0.2" to 2

    private fun key(ip: String, laneNo: Int) = "${GateKey.of(ip)}/$laneNo"

    private fun reports(target: Pair<String, Int>, userMode: Int?, live: Boolean = true) {
        `when`(lookup.read(target.first, target.second)).thenReturn(Reading(userMode?.let { GateLastMode(it, 1) }, live))
    }

    @Test
    fun `연결된 장비가 모드를 보고하고 있으면 묻지 않는다`() {
        reports(lane, 6)
        assertNull(guard.warning(listOf(lane)))
    }

    @Test
    fun `모드를 모르거나 0으로 보고한 레인은 묻는다`() {
        reports(lane, null, live = false)
        reports(other, 0)
        val warning = assertNotNull(guard.warning(listOf(lane, other)))
        assertEquals(listOf(key("10.0.0.1", 1), key("10.0.0.2", 2)), warning.laneKeys)
        assertContains(warning.message, "마지막 모드를 알 수 없음")
        assertContains(warning.message, "2개 — *.*.0.1 (Lane 1), *.*.0.2 (Lane 2)")
    }

    @Test
    fun `저장된 모드뿐인 레인은 묻는다`() {
        reports(lane, 6, live = false)
        assertContains(assertNotNull(guard.warning(listOf(lane))).message, "저장된 모드로 보냄")
    }

    @Test
    fun `방금 모드를 바꾼 레인만 묻는다`() {
        reports(lane, 1)
        reports(other, 1)
        `when`(sends.findLanesWithModeChangeSince(anyString())).thenReturn(listOf(arrayOf("10.0.0.2", 2)))
        assertEquals(listOf(key("10.0.0.2", 2)), assertNotNull(guard.warning(listOf(lane, other))).laneKeys)
    }

    @Test
    fun `최근 변경을 조회하지 못하면 묻는다`() {
        reports(lane, 1)
        `when`(sends.findLanesWithModeChangeSince(anyString())).thenThrow(IllegalStateException("db"))
        assertContains(assertNotNull(guard.warning(listOf(lane))).message, "확인하지 못함")
    }

    @Test
    fun `모드 유지는 고르지 않은 모드를 확인할 수 있으면 묻지 않는다`() {
        reports(lane, 6)
        assertNull(guard.keepWarning("NAMM", listOf(lane)))
        // 둘 다 골랐으면 마지막 모드를 쓰지 않는다.
        reports(lane, null, live = false)
        assertNull(guard.keepWarning("CCLM", listOf(lane)))
    }

    @Test
    fun `모드 유지는 카드 없이 지나는 모드와 모르는 보안 모드를 묻는다`() {
        reports(lane, 4)
        assertContains(assertNotNull(guard.keepWarning("NAMM", listOf(lane))).message, "카드 없이 지날 수 있는 모드")
        assertNull(guard.keepWarning("CFNA", listOf(lane)))

        `when`(lookup.read(lane.first, lane.second)).thenReturn(Reading(GateLastMode(6, 0), true))
        assertContains(assertNotNull(guard.keepWarning("CFNA", listOf(lane))).message, "현재 보안 모드를 알 수 없음")
        assertNull(guard.keepWarning("NAMM", listOf(lane)))
    }

    @Test
    fun `모드 유지 확인은 실제로 보낼 모드에만 유효하다`() {
        reports(lane, 4)
        val confirmed = assertNotNull(guard.keepWarning("NAMM", listOf(lane))).laneKeys
        assertNull(guard.keepWarning("NAMM", listOf(lane), confirmed))
        // 확인한 뒤 고른 모드나 장비의 모드가 바뀌면 다시 묻는다.
        assertNotNull(guard.keepWarning("NAHM", listOf(lane), confirmed))
        reports(lane, 5)
        assertNotNull(guard.keepWarning("NAMM", listOf(lane), confirmed))
    }

    @Test
    fun `확인받은 레인은 다시 묻지 않지만 새로 고른 레인은 묻는다`() {
        reports(lane, 0)
        reports(other, 0)
        assertNull(guard.warning(listOf(lane), listOf(key("10.0.0.1", 1))))
        assertNotNull(guard.warning(listOf(lane, other), listOf(key("10.0.0.1", 1))))
    }
}
