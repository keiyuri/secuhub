package kr.co.securance.secuhub.server.db

import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.server.config.ServerModeConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.LocalDateTime

/** 레인 블록의 위치별로 새 행·갱신·보류를 가르는 저장 규칙. */
class StatusSaveRuleTest {
    private val savedAt = LocalDateTime.of(2026, 12, 24, 10, 0)
    private val interval = Duration.ofMinutes(5)

    private fun packet(vararg values: Pair<Int, Int>, lanes: Int = 1): ByteArray {
        val start = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
        val unit = SpeedGateProtocolConstants.STATUS_DATA_LENGTH
        return ByteArray(start + lanes * unit + SpeedGateProtocolConstants.TAIL_LENGTH).also {
            it[start - 1] = lanes.toByte()
            repeat(lanes) { lane ->
                it[start + lane * unit] = (lane + 1).toByte()
                it[start + lane * unit + 1] = 1
            }
            values.forEach { (offset, value) -> it[start + (lanes - 1) * unit + offset] = value.toByte() }
        }
    }

    private fun decide(from: ByteArray?, to: ByteArray, elapsed: Duration = Duration.ofSeconds(10), start: LocalDateTime = savedAt) =
        StatusSaveRule.decide(from, start.toLocalDate(), 0, to, start.plus(elapsed), elapsed.toMillis(), interval)

    @Test
    fun `모드와 장애와 이벤트가 바뀌면 새 행으로 저장한다`() {
        // 운영, 보안, 진출 시간, 오류 코드, 역방향, 뒤따름, 리모컨, 화재, AC, 비상, AC 실패
        listOf(2, 3, 4, 41, 58, 59, 60, 61, 63, 64, 65, 69, 72).forEach { offset ->
            assertEquals(StatusSaveAction.INSERT, decide(packet(), packet(offset to 1)).action, "발생 $offset")
            assertEquals(StatusSaveAction.INSERT, decide(packet(offset to 1), packet()).action, "해제 $offset")
        }
        listOf(10, 40, 66, 67, 68).forEach { offset ->
            assertEquals(StatusSaveAction.INSERT, decide(packet(), packet(offset to 3)).action, "이상 $offset")
        }
    }

    @Test
    fun `통행 수와 개폐와 감지는 모아 두었다가 간격이 지나면 갱신한다`() {
        listOf(5 to 1, 9 to 1, 10 to 1, 42 to 1, 53 to 1, 57 to 1, 62 to 1, 67 to 2).forEach { change ->
            val soon = decide(packet(), packet(change))
            assertEquals(StatusSaveAction.NONE, soon.action, "$change")
            assertTrue(soon.deferred, "$change")
            assertEquals(StatusSaveAction.UPDATE, decide(packet(), packet(change), interval).action, "$change")
        }
    }

    @Test
    fun `값이 같아도 간격마다 수신 시각을 갱신한다`() {
        assertEquals(StatusSaveRule.Decision(StatusSaveAction.NONE, false), decide(packet(), packet()))
        assertEquals(StatusSaveAction.UPDATE, decide(packet(), packet(), interval).action)
    }

    @Test
    fun `저장한 적이 없거나 날짜가 바뀌면 새 행으로 저장한다`() {
        assertEquals(StatusSaveAction.INSERT, decide(null, packet()).action)
        val lateNight = LocalDateTime.of(2026, 12, 24, 23, 59, 55)
        assertEquals(StatusSaveAction.INSERT, decide(packet(), packet(), start = lateNight).action)
    }

    @Test
    fun `정시 직전에는 밀린 통행만 먼저 갱신한다`() {
        val start = LocalDateTime.of(2026, 12, 24, 10, 57)
        val beforeHour = Duration.ofSeconds(150)
        assertEquals(StatusSaveAction.UPDATE, decide(packet(), packet(9 to 1), beforeHour, start).action)
        assertEquals(StatusSaveAction.NONE, decide(packet(), packet(), beforeHour, start).action)
    }

    @Test
    fun `두 번째 레인의 장애와 센서 분리도 놓치지 않는다`() {
        assertEquals(StatusSaveAction.INSERT, decide(packet(lanes = 2), packet(64 to 1, lanes = 2)).action)
        // 종류까지 모두 0인 레인은 센서가 분리된 것이다. 누계만 살아 있다가 사라져도 연결 변화로 본다.
        assertEquals(StatusSaveAction.INSERT, decide(packet(1 to 0, 9 to 1), packet(1 to 0)).action)
    }

    @Test
    fun `레인 수를 0으로 보내는 1레인 장치도 통행이 바뀔 때마다 새 행을 만들지 않는다`() {
        val laneCountAt = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH - 1
        fun undeclared(vararg values: Pair<Int, Int>) = packet(*values).also { it[laneCountAt] = 0 }

        assertEquals(StatusSaveRule.Decision(StatusSaveAction.NONE, true), decide(undeclared(), undeclared(9 to 1)))
        assertEquals(StatusSaveAction.UPDATE, decide(undeclared(), undeclared(9 to 1), interval).action)
        assertEquals(StatusSaveAction.INSERT, decide(undeclared(), undeclared(2 to 1)).action)
        assertEquals(StatusSaveAction.INSERT, decide(undeclared(), undeclared(64 to 1)).action)
    }

    @Test
    fun `시스템 시계가 뒤로 가도 갱신이 멈추지 않는다`() {
        assertEquals(StatusSaveAction.UPDATE, decide(packet(), packet(), Duration.ofSeconds(-30)).action)
    }

    @Test
    fun `장치별 간격은 3분에서 10분을 벗어나지 않는다`() {
        (1..254).forEach { host ->
            listOf(3L, 5L, 10L).forEach { minutes ->
                val seconds = StatusSaveRule.intervalFor("192.168.0.$host", minutes).seconds
                assertTrue(seconds in 180..600, "$minutes 분 → $seconds 초")
            }
        }
        assertThrows(IllegalArgumentException::class.java) { ServerModeConfig(statusSaveIntervalMinutes = 2) }
        assertThrows(IllegalArgumentException::class.java) { ServerModeConfig(statusSaveIntervalMinutes = 11) }
    }
}
