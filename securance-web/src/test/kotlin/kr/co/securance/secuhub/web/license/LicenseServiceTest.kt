package kr.co.securance.secuhub.web.license

import kr.co.securance.secuhub.common.license.License
import kr.co.securance.secuhub.common.license.LicenseCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import kotlin.test.assertEquals

class LicenseServiceTest {

    @Test
    fun `빌드에 넣는 공개 키는 lic 확장자다`() {
        assertEquals("/license/public-key.lic", LicenseService.PUBLIC_KEY_RESOURCE)
    }

    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    @TempDir lateinit var dir: Path

    private val file get() = dir.resolve("license.lic")

    private fun install(maxClients: Int) =
        Files.writeString(file, LicenseCodec.issue(License("센터", maxClients), keys.private))

    @Test
    fun `라이선스가 없으면 5대다`() {
        val status = LicenseService(file, keys.public).status()

        assertEquals(5, status.maxClients)
        assertEquals(null, status.problem)
    }

    @Test
    fun `파일을 바꾸면 재기동 없이 새 한도를 쓴다`() {
        val service = LicenseService(file, keys.public)
        assertEquals(5, service.status().maxClients)

        install(12)
        assertEquals(12, service.status().maxClients)

        install(30)
        assertEquals(30, service.status().maxClients)
    }

    @Test
    fun `서명이 틀리면 5대로 두고 이유를 알린다`() {
        Files.writeString(file, "licensee=a\nmaxClients=999\nsignature=AAAA\n")

        val status = LicenseService(file, keys.public).status()

        assertEquals(5, status.maxClients)
        assertEquals("라이선스 파일의 서명이 맞지 않습니다", status.problem)
    }

    @Test
    fun `기본값보다 작은 라이선스는 기본값을 줄이지 않는다`() {
        install(2)

        assertEquals(5, LicenseService(file, keys.public).status().maxClients)
    }

    @Test
    fun `공개 키가 없는 빌드는 어떤 라이선스도 받지 않는다`() {
        install(12)

        val status = LicenseService(file, null).status()

        assertEquals(5, status.maxClients)
        assertEquals("이 빌드에 라이선스 공개 키가 없습니다", status.problem)
    }
}
