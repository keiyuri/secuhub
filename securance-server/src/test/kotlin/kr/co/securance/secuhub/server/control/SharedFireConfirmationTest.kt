package kr.co.securance.secuhub.server.control

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** GateControl과 DB를 함께 쓰면 확인 여부가 `fire_close_yn`에 남는다. 단독 DB에는 그 열이 없다. */
class SharedFireConfirmationTest {

    private fun row(id: Long) = DataReceiveAnalysis(
        analId = id, analDate = "202612290900", analTp = "EVT", analType = "B", grpId = 1L,
        dtlIp = "192.168.0.10", dtlLaneNo = 1, rcvDate = "202612290900", errType = 3, resolveYn = "N",
    )

    @Test
    fun `단독 DB에서는 열을 읽지 않는다`() {
        val repository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(repository.countFireCloseColumn()).thenReturn(0L)
        val service = GateFaultResolutionService(repository)

        assertFalse(service.isConfirmedInSharedDb(row(1L)))
        assertFalse(service.isConfirmedInSharedDb(row(2L)))

        verify(repository, never()).findFireCloseYn(anyLong(), anyString())
        // 열이 있는지는 한 번만 확인한다.
        verify(repository, times(1)).countFireCloseColumn()
    }

    @Test
    fun `공용 DB에서는 확인 표시가 Y인 행만 확인한 것으로 본다`() {
        val repository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(repository.countFireCloseColumn()).thenReturn(1L)
        `when`(repository.findFireCloseYn(1L, "202612290900")).thenReturn("Y")
        `when`(repository.findFireCloseYn(2L, "202612290900")).thenReturn("N")
        val service = GateFaultResolutionService(repository)

        assertTrue(service.isConfirmedInSharedDb(row(1L)))
        assertFalse(service.isConfirmedInSharedDb(row(2L)))
    }

    @Test
    fun `해제는 7일 전 0시를 경계로 옛 행을 미확인이어도 함께 푼다`() {
        val bounds = mutableListOf<Any?>()
        val service = GateFaultResolutionService(
            mock(DataReceiveAnalysisRepository::class.java) { call ->
                when (call.method.name) {
                    "countFireCloseColumn" -> 1L
                    "findUnconfirmedAlarmIds" -> { bounds += call.arguments[2]; emptyList<Long>() }
                    "clearEndedFireEmergency" -> { bounds += call.arguments[6]; 0 }
                    else -> null
                }
            },
        )

        service.clearFireEmergency("192.168.0.10", 1, "admin")

        val expected = LocalDate.now().minusDays(7).format(DateTimeFormatter.BASIC_ISO_DATE) + "0000"
        assertEquals(listOf<Any?>(expected, expected), bounds)
    }

    @Test
    fun `공용 DB의 해제는 확인하지 않은 화재 비상을 뺀다`() {
        val kept = mutableListOf<Any?>()
        fun serviceFor(columns: Long) = GateFaultResolutionService(
            mock(DataReceiveAnalysisRepository::class.java) { call ->
                when (call.method.name) {
                    "countFireCloseColumn" -> columns
                    "findUnconfirmedAlarmIds" -> listOf(7L)
                    "clearEndedFireEmergency" -> { kept += call.arguments[5]; 0 }
                    else -> null
                }
            },
        )

        serviceFor(1L).clearFireEmergency("192.168.0.10", 1, "admin")
        serviceFor(0L).clearFireEmergency("192.168.0.10", 1, "admin")

        assertEquals(listOf<Any?>(listOf(7L), listOf(-1L)), kept)
    }
}
