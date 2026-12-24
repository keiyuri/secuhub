package kr.co.securance.secuhub.web.common

import kr.co.securance.secuhub.common.util.IpMaskingUtil
import org.springframework.stereotype.Component

/**
 * Thymeleaf 템플릿에서 `${@ipDisplay.mask(...)}`로 호출하는 IP 마스킹 헬퍼.
 *
 * 게이트 IP는 권한과 관계없이 모든 사용자에게 가린다(2026-12-24 사용자 확인). 원본은 서버 로그와 DB에만 남기고
 * 브라우저로 보내지 않는다. 제어 요청의 대상은 [GateKey]로 받는다.
 */
@Component("ipDisplay")
class IpDisplayUtil {
    fun mask(ip: String?): String = IpMaskingUtil.display(ip)
}
