package kr.co.securance.secuhub.web.license

import kr.co.securance.secuhub.common.license.License
import kr.co.securance.secuhub.common.license.LicenseCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClientRegistryTest {

    @Test
    fun `등록 목록의 기본 파일은 ctlg 확장자다`() {
        assertEquals("./data/clients.ctlg", ClientRegistry.DEFAULT_FILE)
    }

    @TempDir
    lateinit var dir: Path

    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val file get() = dir.resolve("data/clients.ctlg")
    private fun registry() = ClientRegistry(file, LicenseService(dir.resolve("license.lic"), keys.public))

    private fun issue(count: Int) =
        Files.writeString(dir.resolve("license.lic"), LicenseCodec.issue(License("고객사", count), keys.private))

    private fun ip(n: Int) = "10.0.0.$n"

    @Test
    fun `처음 접속한 주소를 5개까지 등록하고 여섯 번째는 거부한다`() {
        val registry = registry()

        (1..5).forEach { assertTrue(registry.register(ip(it))) }

        assertFalse(registry.canConnect(ip(6)))
        assertFalse(registry.register(ip(6)))
        assertEquals((1..5).map(::ip), registry.registered())
    }

    @Test
    fun `등록한 주소는 다시 만들어도 남고 중복 등록하지 않는다`() {
        registry().register(ip(1))
        registry().register(ip(1))

        assertEquals(listOf(ip(1)), registry().registered())
    }

    @Test
    fun `확인만으로는 등록하지 않는다`() {
        assertTrue(registry().canConnect(ip(1)))
        assertEquals(emptyList(), registry().registered())
    }

    @Test
    fun `라이선스를 올리면 더 등록할 수 있다`() {
        val registry = registry()
        (1..5).forEach { registry.register(ip(it)) }

        issue(6)

        assertTrue(registry.register(ip(6)))
        assertFalse(registry.register(ip(7)))
    }

    @Test
    fun `한도가 줄면 먼저 등록한 주소만 접속한다`() {
        issue(6)
        (1..6).forEach { registry().register(ip(it)) }

        Files.delete(dir.resolve("license.lic"))

        assertTrue(registry().canConnect(ip(5)))
        assertFalse(registry().canConnect(ip(6)))
    }

    @Test
    fun `파일에서 지운 자리는 다시 쓸 수 있고 주석과 마지막 줄바꿈 누락은 견딘다`() {
        Files.createDirectories(file.parent)
        Files.writeString(file, "# 관리 PC\r\n${ip(1)}\r\n\r\n${ip(2)}")
        val registry = registry()

        registry.register(ip(3))

        assertEquals(listOf(ip(1), ip(2), ip(3)), registry.registered())
    }

    @Test
    fun `손으로 고친 파일의 BOM과 줄 끝 주석과 다른 인코딩을 견딘다`() {
        Files.createDirectories(file.parent)
        val ansiComment = byteArrayOf(0xB0.toByte(), 0xFC.toByte()) // CP949로 저장한 한글
        Files.write(
            file,
            "\uFEFF${ip(1)}  # PC\n# ".toByteArray() + ansiComment + "\n${ip(2)}".toByteArray() + "\n".toByteArray(),
        )

        assertEquals(listOf(ip(1), ip(2)), registry().registered())
    }

    @Test
    fun `같은 IPv6 주소의 다른 표기는 하나로 본다`() {
        Files.createDirectories(file.parent)
        Files.writeString(file, "::1\n")
        val registry = registry()

        assertTrue(registry.register("0:0:0:0:0:0:0:1"))

        assertEquals(listOf("0:0:0:0:0:0:0:1"), registry.registered())
        assertEquals(1, Files.readAllLines(file).size)
    }

    @Test
    fun `샵 없이 주소 뒤에 적은 메모는 무시해 자리를 두 번 쓰지 않는다`() {
        Files.createDirectories(file.parent)
        Files.writeString(file, "${ip(1)} 사무실\n${ip(2)}\t경비실\n")
        val registry = registry()

        assertTrue(registry.register(ip(1)))

        assertEquals(listOf(ip(1), ip(2)), registry.registered())
    }

    @Test
    fun `목록 파일을 잠시 읽지 못하면 마지막으로 읽은 목록으로 판단한다`() {
        val registry = registry()
        (1..5).forEach { assertTrue(registry.register(ip(it))) }
        // 같은 이름의 폴더는 존재하지만 읽을 수 없다(편집기 잠금·권한 오류와 같은 IOException).
        Files.delete(file)
        Files.createDirectory(file)

        assertEquals((1..5).map(::ip), registry.registered())
        assertTrue(registry.register(ip(1)))
        assertFalse(registry.canConnect(ip(6)))
        assertFalse(registry.register(ip(6)))
    }

    @Test
    fun `한 번도 읽지 못한 목록은 비었다고 보지 않는다`() {
        Files.createDirectories(file)

        // 빈 목록으로 보면 한도를 넘은 주소까지 허용한다.
        assertFailsWith<IOException> { registry().canConnect(ip(1)) }
    }
}
