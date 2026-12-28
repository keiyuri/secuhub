package kr.co.securance.secuhub.web.net

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ssl.SslBundle
import org.springframework.boot.ssl.pem.PemSslStoreBundle
import org.springframework.boot.ssl.pem.PemSslStoreDetails
import org.springframework.boot.tomcat.TomcatConnectorCustomizer
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory
import org.springframework.boot.web.server.WebServerFactoryCustomizer
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import javax.net.ssl.SSLContext

/**
 * 웹 포트 하나에서 설정과 다른 방식(http/https)으로 들어온 접속을 올바른 주소로 넘긴다.
 *
 * - `server.ssl`로 HTTPS를 여는 서버: http 접속 → https
 * - HTTP로 여는 서버: https 접속 → http. TLS 응답에 쓸 [certificate]·[privateKey](PEM)가 있어야 한다.
 */
@Component
class SchemeRedirectCustomizer(
    @Value("\${securance.web.scheme-redirect.enabled:true}") private val enabled: Boolean,
    @Value("\${securance.web.scheme-redirect.certificate:}") private val certificate: String,
    @Value("\${securance.web.scheme-redirect.private-key:}") private val privateKey: String,
) : WebServerFactoryCustomizer<TomcatServletWebServerFactory>, Ordered {

    override fun customize(factory: TomcatServletWebServerFactory) {
        if (!enabled) return
        require(certificate.isBlank() == privateKey.isBlank()) {
            "securance.web.scheme-redirect.certificate와 private-key는 함께 지정해야 합니다."
        }
        val context = if (certificate.isBlank()) null else redirectContext()
        factory.protocol = SchemeRedirectProtocol::class.java.name
        factory.addConnectorCustomizers(
            TomcatConnectorCustomizer { connector ->
                (connector.protocolHandler as SchemeRedirectProtocol).tlsRedirectContext = context
            },
        )
    }

    private fun redirectContext(): SSLContext {
        val details = PemSslStoreDetails.forCertificate(certificate).withPrivateKey(privateKey)
        return SslBundle.of(PemSslStoreBundle(details, null)).createSslContext()
    }

    override fun getOrder(): Int = Ordered.LOWEST_PRECEDENCE
}
