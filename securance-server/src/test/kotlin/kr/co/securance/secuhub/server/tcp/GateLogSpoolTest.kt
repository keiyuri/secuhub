package kr.co.securance.secuhub.server.tcp

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class GateLogSpoolTest {
    @TempDir
    lateinit var directory: File

    private fun spool() = GateLogSpool(directory.path)

    private fun logs(ip: String) = SpooledGateLogs(ip, 1, byteArrayOf(1, 2, 3))

    @Test
    fun `보존한 로그는 다시 만든 보존소에서도 재저장되고 한 번만 처리된다`() {
        spool().append(logs("10.0.0.1"))

        val saved = mutableListOf<SpooledGateLogs>()
        assertEquals(1, spool().replay { saved.add(it) })
        assertEquals("10.0.0.1", saved.single().dtlIp)
        assertContentEquals(byteArrayOf(1, 2, 3), saved.single().data)
        assertEquals(0, spool().replay { true })
    }

    @Test
    fun `재저장에 실패한 줄부터는 남겨 둔다`() {
        val spool = spool()
        spool.append(logs("10.0.0.1"))
        spool.append(logs("10.0.0.2"))

        assertEquals(1, spool.replay { it.dtlIp == "10.0.0.1" })

        val saved = mutableListOf<String>()
        spool.replay { saved.add(it.dtlIp) }
        assertEquals(listOf("10.0.0.2"), saved)
    }
}
