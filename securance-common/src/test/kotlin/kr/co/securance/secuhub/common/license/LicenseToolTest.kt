package kr.co.securance.secuhub.common.license

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.assertEquals

class LicenseToolTest {

    @TempDir lateinit var dir: Path

    private val private get() = dir.resolve("keys/private-key.lic")
    private val public get() = dir.resolve("public-key.lic")

    private fun keygen() = main(arrayOf("keygen", private.toString(), public.toString()))

    @Test
    fun `개인 키는 소유자만 읽을 수 있게 만든다`() {
        keygen()

        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(private)))
        } else {
            val view = Files.getFileAttributeView(private, AclFileAttributeView::class.java)
            assertEquals(listOf(view.owner), view.acl.map { it.principal() }.distinct())
        }
    }

    @Test
    fun `만든 키로 발급한 라이선스는 공개 키로 확인된다`() {
        keygen()
        val file = dir.resolve("license.lic")

        main(arrayOf("issue", private.toString(), file.toString(), "7", "센터"))

        val key = LicenseCodec.publicKey(Files.readString(public))
        assertEquals(License("센터", 7), LicenseCodec.verify(Files.readString(file), key))
    }

    @Test
    fun `공개 키를 둘 폴더가 없으면 만든다`() {
        val nested = dir.resolve("dist/public-key.lic")

        main(arrayOf("keygen", private.toString(), nested.toString()))

        LicenseCodec.publicKey(Files.readString(nested))
    }

    @Test
    fun `이미 있는 개인 키는 덮어쓰지 않는다`() {
        keygen()
        val before = Files.readString(private)

        assertThrows<IllegalArgumentException> { keygen() }
        assertEquals(before, Files.readString(private))
    }
}
