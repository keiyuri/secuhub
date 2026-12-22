package kr.co.securance.secuhub.web.gate

import jakarta.validation.Validation
import kr.co.securance.secuhub.web.schedule.TimeZoneForm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LaneNumberValidationTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun valid(lane: Int) =
        validator.validateProperty(GateDetailForm(dtlLaneNo = lane), "dtlLaneNo").isEmpty()

    @Test
    fun `레인 번호는 프로토콜이 표현하는 1에서 255까지만 받는다`() {
        assertEquals(listOf(false, true, true, false), listOf(0, 1, 255, 256).map(::valid))
    }

    @Test
    fun `타임존 명칭과 설명은 컬럼 길이를 넘을 수 없다`() {
        for ((field, length) in listOf("timezoneName" to 101, "timezoneDesc" to 201)) {
            val form = TimeZoneForm(timezoneName = "a".repeat(101), timezoneDesc = "a".repeat(201))
            assertFalse(validator.validateProperty(form, field).isEmpty(), "$field $length")
        }
    }
}
