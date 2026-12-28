package kr.co.securance.secuhub.common.license

import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** 라이선스가 허용하는 내용. [maxClients]는 등록할 수 있는 클라이언트 주소 수다. */
data class License(val licensee: String, val maxClients: Int)

/**
 * 라이선스 파일(`key=value` 줄 + 마지막 `signature=` 줄)의 발급과 검증.
 *
 * 고객 서버에는 공개 키만 두므로 파일을 고치거나 새로 만들어도 서명이 맞지 않는다.
 * 사람이 열어 내용을 확인할 수 있도록 본문은 평문으로 둔다.
 */
object LicenseCodec {
    private const val ALGORITHM = "Ed25519"
    private const val SIGNATURE = "signature="

    fun issue(license: License, key: PrivateKey): String {
        require(license.maxClients >= 1) { "maxClients는 1 이상이어야 합니다." }
        require('\n' !in license.licensee && '\r' !in license.licensee) { "licensee에는 줄바꿈을 넣을 수 없습니다." }
        val body = "licensee=${license.licensee}\nmaxClients=${license.maxClients}\n"
        val signature = Signature.getInstance(ALGORITHM).run {
            initSign(key)
            update(body.toByteArray())
            sign()
        }
        return body + SIGNATURE + Base64.getEncoder().encodeToString(signature) + "\n"
    }

    /** 서명이 맞지 않거나 형식이 틀리면 null. */
    fun verify(text: String, key: PublicKey): License? = runCatching {
        // 고객이 윈도우 편집기로 저장해도 읽히게 줄바꿈과 BOM을 맞춘다.
        val normalized = text.removePrefix("\uFEFF").replace("\r\n", "\n").trimEnd('\n')
        val body = normalized.substringBeforeLast('\n') + "\n"
        val last = normalized.substringAfterLast('\n')
        if (!last.startsWith(SIGNATURE)) return null
        val valid = Signature.getInstance(ALGORITHM).run {
            initVerify(key)
            update(body.toByteArray())
            verify(Base64.getDecoder().decode(last.removePrefix(SIGNATURE).trim()))
        }
        if (!valid) return null
        val values = body.trimEnd('\n').lines().associate { it.substringBefore('=') to it.substringAfter('=') }
        License(values.getValue("licensee"), values.getValue("maxClients").toInt()).takeIf { it.maxClients >= 1 }
    }.getOrNull()

    fun encode(key: java.security.Key): String = Base64.getEncoder().encodeToString(key.encoded)

    fun publicKey(base64: String): PublicKey =
        KeyFactory.getInstance(ALGORITHM).generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())))

    fun privateKey(base64: String): PrivateKey =
        KeyFactory.getInstance(ALGORITHM).generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64.trim())))
}
