package kr.co.securance.secuhub.server.tcp

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class GateLogSpoolTest {
    @TempDir
    lateinit var directory: File

    /** 로그 엔트리 1건(36바이트). */
    private val entry = ByteArray(36) { it.toByte() }

    private fun spool() = GateLogSpool(directory.path)

    private fun logs(ip: String) = SpooledGateLogs(ip, 1, entry)

    @Test
    fun `보존한 로그는 다시 만든 보존소에서도 재저장되고 한 번만 처리된다`() {
        spool().append(logs("10.0.0.1"))

        val saved = mutableListOf<SpooledGateLogs>()
        assertEquals(1, spool().replay { saved.add(it) })
        assertEquals("10.0.0.1", saved.single().dtlIp)
        assertContentEquals(entry, saved.single().data)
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

    @Test
    fun `앞선 쓰기가 잘렸어도 다음 로그는 재저장된다`() {
        // 디스크 부족이나 강제 종료로 줄 중간에서 끊긴 파일.
        File(directory, "pending.tsv").writeText("10.0.0.9\t1\t0001")
        spool().append(logs("10.0.0.1"))

        val saved = mutableListOf<String>()
        spool().replay { saved.add(it.dtlIp) }

        assertEquals(listOf("10.0.0.1"), saved)
        assertEquals(listOf("10.0.0.9\t1\t0001"), File(directory, "rejected.tsv").readLines())
    }

    @Test
    fun `건수보다 짧은 로그는 일부만 저장하지 않고 따로 남긴다`() {
        spool().append(SpooledGateLogs("10.0.0.1", 2, entry))

        assertEquals(1, spool().replay { error("저장하면 안 된다") })
        assertEquals(1, File(directory, "rejected.tsv").readLines().size)
    }
}
