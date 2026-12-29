package kr.co.securance.secuhub.web.dashboard

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SystemStatusTest {

    @Test
    fun `여유가 있으면 문제가 없다`() {
        assertTrue(SystemStatus(2, 5, HostStatus(10, 40, 50)).problems.isEmpty())
    }

    @Test
    fun `자원 부족과 한도 도달과 라이선스 오류를 서버 문제로 알린다`() {
        val status = SystemStatus(5, 5, HostStatus(95, 90, 9), "라이선스 파일의 서명이 맞지 않습니다")

        assertEquals(
            listOf(
                "라이선스 파일의 서명이 맞지 않습니다",
                "등록 클라이언트가 한도(5)에 도달했습니다",
                "CPU 사용률 95%",
                "메모리 사용률 90%",
                "저장 공간 여유율 9%",
            ),
            status.problems,
        )
    }

    @Test
    fun `저장 공간은 여유율이라 10퍼센트 이하일 때만 문제다`() {
        assertEquals(listOf("저장 공간 여유율 10%"), SystemStatus(0, 5, HostStatus(null, null, 10)).problems)
        assertTrue(SystemStatus(0, 5, HostStatus(null, null, 11)).problems.isEmpty())
        assertTrue(SystemStatus(0, 5, HostStatus(null, null, 95)).problems.isEmpty())
    }

    @Test
    fun `여유율이 40퍼센트 미만이면 주의, 20퍼센트 미만이면 경고다`() {
        fun level(disk: Int?) = SystemStatus(0, 5, HostStatus(null, null, disk)).diskLevel

        assertEquals(listOf(null, "caution", "caution", "warning", "warning", null), listOf(40, 39, 20, 19, 0, null).map(::level))
    }

    @Test
    fun `주의와 경고 기준은 설정값을 따르고 경고 기준은 주의 기준을 넘지 못한다`() {
        fun level(disk: Int, caution: Int, warning: Int) =
            SystemStatus(0, 5, HostStatus(null, null, disk), diskThresholds = DiskThresholds.of(caution, warning)).diskLevel

        assertEquals("caution", level(55, 60, 30))
        assertEquals("warning", level(29, 60, 30))
        assertEquals("warning", level(49, 50, 90))
        assertEquals(null, level(50, 50, 90))
        assertEquals(DiskThresholds(100, 0), DiskThresholds.of(150, -5))
    }

    @Test
    fun `CPU와 메모리는 60퍼센트를 넘으면 주의, 80퍼센트를 넘으면 경고다`() {
        val values = listOf(60, 61, 80, 81, 100, null)
        val expected = listOf(null, "caution", "caution", "warning", "warning", null)

        assertEquals(expected, values.map { SystemStatus(0, 5, HostStatus(it, null, null)).cpuLevel })
        assertEquals(expected, values.map { SystemStatus(0, 5, HostStatus(null, it, null)).memoryLevel })
    }

    @Test
    fun `사용률 기준은 설정값을 따르고 경고 기준은 주의 기준보다 낮아지지 않는다`() {
        fun level(cpu: Int, caution: Int, warning: Int) =
            SystemStatus(0, 5, HostStatus(cpu, null, null), usageThresholds = UsageThresholds.of(caution, warning)).cpuLevel

        assertEquals("caution", level(51, 50, 70))
        assertEquals("warning", level(71, 50, 70))
        assertEquals("warning", level(71, 70, 50))
        assertEquals(null, level(70, 70, 50))
        assertEquals(UsageThresholds(0, 100), UsageThresholds.of(-5, 150))
    }

    @Test
    fun `읽지 못한 자원은 문제로 세지 않는다`() {
        assertTrue(SystemStatus(0, 5, HostStatus(null, null, null)).problems.isEmpty())
    }

    @Test
    fun `실시간 갱신으로 보내는 JSON에 게이지 단계가 담긴다`() {
        val json = tools.jackson.databind.ObjectMapper()
            .writeValueAsString(SystemStatus(0, 5, HostStatus(61, 81, 39)))
        listOf("\"cpuLevel\":\"caution\"", "\"memoryLevel\":\"warning\"", "\"diskLevel\":\"caution\"")
            .forEach { kotlin.test.assertTrue(it in json, "$it 없음: $json") }
    }
}
