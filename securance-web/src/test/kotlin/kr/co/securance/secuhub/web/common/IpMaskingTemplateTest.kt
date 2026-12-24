package kr.co.securance.secuhub.web.common

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 새 화면을 추가할 때 가리지 않은 IP가 다시 나가지 않도록 템플릿 전체를 훑는다. */
class IpMaskingTemplateTest {

    @Test
    fun `템플릿은 게이트와 서버 IP를 가려서만 내보낸다`() {
        val root = File(checkNotNull(javaClass.getResource("/templates")).toURI())
        val files = root.walk().filter { it.extension == "html" }.toList()
        assertTrue(files.isNotEmpty())
        val leaks = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                val rest = line.replace(Regex("""@ipDisplay\.mask\(\w+\.(dtlIp|sndServer)\)"""), "")
                if (Regex("""\w\.(dtlIp|sndServer)\b""").containsMatchIn(rest)) "${file.name}:${index + 1}" else null
            }
        }
        assertEquals(emptyList(), leaks)
    }
}
