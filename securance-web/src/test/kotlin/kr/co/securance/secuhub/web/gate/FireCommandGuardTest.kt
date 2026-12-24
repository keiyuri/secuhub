package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class FireCommandGuardTest {
    private val repository = mock(DataReceiveAnalysisRepository::class.java)
    private val guard = FireCommandGuard(repository)
    private val targets = listOf("10.0.0.1" to 1)

    private fun burning(vararg rows: Array<Any>) {
        `when`(repository.findBurningLanes(anyString())).thenReturn(rows.toList())
    }

    @Test
    fun `화재 레인에 폐쇄 명령을 보내면 경고한다`() {
        burning(arrayOf("10.0.0.1", 1))
        val warning = guard.warning("CLMM", targets)
        assertNotNull(warning)
        assertEquals(true, warning!!.contains("*.*.0.1 (Lane 1)"))
    }

    @Test
    fun `개방 명령은 화재 중에도 묻지 않는다`() {
        burning(arrayOf("10.0.0.1", 1))
        assertNull(guard.warning("OPNA", targets))
        assertNull(guard.warning("RP", targets))
    }

    @Test
    fun `다른 레인의 화재는 대상이 아니다`() {
        burning(arrayOf("10.0.0.1", 2))
        assertNull(guard.warning("CLMM", targets))
    }

    @Test
    fun `화재 상태를 확인하지 못하면 경고한다`() {
        `when`(repository.findBurningLanes(anyString())).thenThrow(IllegalStateException("db"))
        assertNotNull(guard.warning("CLMM", targets))
    }
}
