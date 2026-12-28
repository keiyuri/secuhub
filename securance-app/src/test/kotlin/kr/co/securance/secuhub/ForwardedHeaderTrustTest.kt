package kr.co.securance.secuhub

import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.io.ClassPathResource
import kotlin.test.assertEquals

/**
 * 접속 제한은 접속 주소를 믿는다. `server.forward-headers-strategy: native`를 켜면 Tomcat 기본값은 사설망 전체를
 * 신뢰하는 프록시로 봐서, 사내 PC가 `X-Forwarded-For`로 등록된 주소를 사칭할 수 있다.
 */
class ForwardedHeaderTrustTest {

    @Test
    fun `프록시 설정을 켜도 같은 서버의 프록시만 믿는다`() {
        val sources = YamlPropertySourceLoader().load("application", ClassPathResource("application.yml"))

        val trusted = sources.firstNotNullOfOrNull { it.getProperty("server.tomcat.remoteip.internal-proxies") }

        assertEquals("127.0.0.0/8, ::1/128", trusted)
    }
}
