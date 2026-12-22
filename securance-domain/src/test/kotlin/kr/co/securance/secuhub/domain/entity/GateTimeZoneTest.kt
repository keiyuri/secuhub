package kr.co.securance.secuhub.domain.entity

import kotlin.test.Test
import kotlin.test.assertTrue

class GateTimeZoneTest {
    @Test
    fun `새 타임존의 슬롯 열은 NULL이 아닌 빈 문자열이다`() {
        val tz = GateTimeZone(timezoneName = "t", timezoneHexData = "")

        val slots = listOf(
            tz.timezoneFr1, tz.timezoneTo1, tz.timezoneDay1, tz.timezoneFr2, tz.timezoneTo2, tz.timezoneDay2,
            tz.timezoneFr3, tz.timezoneTo3, tz.timezoneDay3, tz.timezoneFr4, tz.timezoneTo4, tz.timezoneDay4,
        )
        assertTrue(slots.all { it == "" })
    }
}
