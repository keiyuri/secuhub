package kr.co.securance.secuhub.web.license

import kr.co.securance.secuhub.common.license.LicenseCodec
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.security.PublicKey

/** 지금 적용되는 한도. [problem]은 라이선스 파일이 있는데도 쓰지 못한 이유다. */
data class LicenseStatus(val maxClients: Int, val licensee: String? = null, val problem: String? = null)

/**
 * 라이선스 파일을 읽어 클라이언트 등록 한도를 정한다. 파일만 바꾸면 되도록 부를 때마다 읽는다
 * (로그인, 대시보드 갱신, 여섯 번째부터의 클라이언트 요청에서 불린다. 파일이 작아 캐시하지 않는다).
 */
class LicenseService(private val file: Path, private val publicKey: PublicKey?) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile private var lastLogged: LicenseStatus? = null

    fun status(): LicenseStatus = read().also { status ->
        // 5초마다 불리므로 달라졌을 때만 남긴다.
        if (status == lastLogged) return@also
        lastLogged = status
        if (status.problem != null) log.warn("{} — 클라이언트 {}개로 제한합니다: {}", status.problem, status.maxClients, file)
        else log.info("클라이언트 등록 한도 {} (라이선스: {})", status.maxClients, status.licensee ?: "없음")
    }

    private fun read(): LicenseStatus {
        if (!Files.exists(file)) return LicenseStatus(DEFAULT_MAX_CLIENTS)
        if (publicKey == null) return rejected("이 빌드에 라이선스 공개 키가 없습니다")
        val text = runCatching { Files.readString(file) }.getOrNull() ?: return rejected("라이선스 파일을 읽지 못했습니다")
        val license = LicenseCodec.verify(text, publicKey) ?: return rejected("라이선스 파일의 서명이 맞지 않습니다")
        return LicenseStatus(maxOf(license.maxClients, DEFAULT_MAX_CLIENTS), license.licensee)
    }

    private fun rejected(problem: String) = LicenseStatus(DEFAULT_MAX_CLIENTS, problem = problem)

    companion object {
        const val DEFAULT_MAX_CLIENTS = 5
        const val PUBLIC_KEY_RESOURCE = "/license/public-key.lic"

        /** 고객이 바꿔 끼우지 못하도록 설정이 아니라 빌드에 넣은 값만 읽는다. */
        fun embeddedPublicKey(): PublicKey? = LicenseService::class.java.getResourceAsStream(PUBLIC_KEY_RESOURCE)
            ?.use { LicenseCodec.publicKey(it.readBytes().decodeToString()) }
    }
}
