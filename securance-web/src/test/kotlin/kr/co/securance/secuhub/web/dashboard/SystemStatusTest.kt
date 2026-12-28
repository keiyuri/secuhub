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
        val status = SystemStatus(5, 5, HostStatus(95, 90, 91), "라이선스 파일의 서명이 맞지 않습니다")

        assertEquals(
            listOf(
                "라이선스 파일의 서명이 맞지 않습니다",
                "등록 클라이언트가 한도(5)에 도달했습니다",
                "CPU 사용률 95%",
                "메모리 사용률 90%",
                "디스크 사용률 91%",
            ),
            status.problems,
        )
    }

    @Test
    fun `읽지 못한 자원은 문제로 세지 않는다`() {
        assertTrue(SystemStatus(0, 5, HostStatus(null, null, null)).problems.isEmpty())
    }
}
