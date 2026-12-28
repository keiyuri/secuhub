package kr.co.securance.secuhub.common.license

import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LicenseCodecTest {

    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    @Test
    fun `발급한 라이선스는 내용을 그대로 읽는다`() {
        val text = LicenseCodec.issue(License("본관 센터", 20), keys.private)

        assertEquals(License("본관 센터", 20), LicenseCodec.verify(text, keys.public))
    }

    @Test
    fun `줄바꿈이 CRLF로 바뀌어도 읽는다`() {
        val text = LicenseCodec.issue(License("a", 8), keys.private).replace("\n", "\r\n")

        assertEquals(8, LicenseCodec.verify(text, keys.public)?.maxClients)
    }

    @Test
    fun `접속 수를 고친 라이선스는 거부한다`() {
        val text = LicenseCodec.issue(License("a", 8), keys.private).replace("maxClients=8", "maxClients=800")

        assertNull(LicenseCodec.verify(text, keys.public))
    }

    @Test
    fun `서명 뒤에 덧붙인 줄은 거부한다`() {
        val text = LicenseCodec.issue(License("a", 8), keys.private) + "maxClients=800\n"

        assertNull(LicenseCodec.verify(text, keys.public))
    }

    @Test
    fun `다른 키로 서명했거나 형식이 아니면 거부한다`() {
        val other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

        assertNull(LicenseCodec.verify(LicenseCodec.issue(License("a", 8), other.private), keys.public))
        assertNull(LicenseCodec.verify("", keys.public))
        assertNull(LicenseCodec.verify("maxClients=8\nsignature=!!!\n", keys.public))
    }

    @Test
    fun `키는 문자열로 바꿨다가 되돌릴 수 있다`() {
        val public = LicenseCodec.publicKey(LicenseCodec.encode(keys.public))
        val private = LicenseCodec.privateKey(LicenseCodec.encode(keys.private))

        assertEquals(9, LicenseCodec.verify(LicenseCodec.issue(License("a", 9), private), public)?.maxClients)
    }
}
