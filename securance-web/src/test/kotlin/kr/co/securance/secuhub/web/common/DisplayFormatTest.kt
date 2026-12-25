package kr.co.securance.secuhub.web.common

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

/** GateControl(Net10)·SecurePro 화면과 같은 표시 형식인지 확인한다. */
class DisplayFormatTest {

    @Test
    fun `DB의 숫자 일시를 분 단위까지 구분자를 넣어 보여 준다`() {
        assertEquals("2026-12-25 09:05", DisplayFormat.dateTime("202612250905"))
        assertEquals("2026-12-25 09:05", DisplayFormat.dateTime("20261225090531"))
        assertEquals("2026-12-25", DisplayFormat.dateTime("20261225"))
    }

    @Test
    fun `초까지 필요한 일시는 초를 남기고 초가 없으면 만들어 내지 않는다`() {
        assertEquals("2026-12-25 09:05:31", DisplayFormat.dateTimeSeconds("20261225090531"))
        assertEquals("2026-12-25 09:05", DisplayFormat.dateTimeSeconds("202612250905"))
        assertEquals("2026-12-25 09:05:00", DisplayFormat.dateTimeSeconds(LocalDateTime.of(2026, 12, 25, 9, 5)))
    }

    @Test
    fun `알 수 없는 값은 고치지 않고 그대로 보여 준다`() {
        assertEquals("", DisplayFormat.dateTime(null as String?))
        assertEquals("", DisplayFormat.dateTime(""))
        assertEquals("2026-12-25", DisplayFormat.dateTime("2026-12-25"))
        assertEquals("2026122509", DisplayFormat.dateTime("2026122509"))
        assertEquals("", DisplayFormat.dateTime(null as LocalDateTime?))
    }

    @Test
    fun `날짜 객체에는 T와 소수점 초를 내보내지 않는다`() {
        assertEquals("2026-12-25 09:05", DisplayFormat.dateTime(LocalDateTime.of(2026, 12, 25, 9, 5, 31, 123_000_000)))
    }

    @Test
    fun `건수에는 천 단위 쉼표를 넣고 읽지 못한 값은 0이 아니라 줄표로 보여 준다`() {
        assertEquals("1,234,567", DisplayFormat.count(1_234_567L))
        assertEquals("999", DisplayFormat.count(999))
        assertEquals("0", DisplayFormat.count(0))
        assertEquals("—", DisplayFormat.count(null))
    }

    @Test
    fun `저장 코드는 검색 조건과 같은 이름으로 보여 준다`() {
        assertEquals(listOf("정상", "이벤트", "문제", "상태", "파싱오류"), listOf("NOR", "EVT", "PLM", "STA", "ERR").map(DisplayFormat::analType))
        assertEquals("ZZZ", DisplayFormat.analType("ZZZ"))
        assertEquals(listOf("전송됨", "대기", "X"), listOf("Y", "N", "X").map(DisplayFormat::sent))
    }

    @Test
    fun `장애가 아닌 미해결 행은 대시보드처럼 줄표로 보여 준다`() {
        assertEquals("해결", DisplayFormat.resolved("Y", fault = true))
        assertEquals("미해결", DisplayFormat.resolved("N", fault = true))
        assertEquals("-", DisplayFormat.resolved("N", fault = false))
    }
}
