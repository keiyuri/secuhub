package kr.co.securance.secuhub.web.report

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GateLogEventTypeLabelsTest {

    @Test
    fun `문서의 이벤트 유형은 모두 이름이 있고 검색 목록과 같다`() {
        val documented = listOf(0x01, 0x08, 0x10, 0x18, 0x20, 0x30, 0x40)

        assertEquals(documented, GateLogEventTypeLabels.options.map { it.first })
        for ((code, label) in GateLogEventTypeLabels.options) assertEquals(label, GateLogEventTypeLabels.label(code))
    }
}
