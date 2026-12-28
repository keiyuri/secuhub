package kr.co.securance.secuhub.web.net

import org.apache.coyote.http11.Http11NioProtocol
import org.apache.tomcat.util.net.NioChannel
import org.apache.tomcat.util.net.NioEndpoint
import org.apache.tomcat.util.net.SocketBufferHandler
import java.util.concurrent.Semaphore
import javax.net.ssl.SSLContext

/**
 * Tomcat은 한 포트를 HTTP나 HTTPS 중 하나로만 연다. 연결의 첫 바이트를 보고 반대 방식을 가려내도록
 * 채널만 바꿔 끼운다. 별도 중계 프로세스를 두지 않아 접속자 IP가 그대로 남는다.
 * Tomcat이 클래스 이름으로 만들기 때문에 인자 없는 생성자가 필요하다.
 */
class SchemeRedirectProtocol private constructor(private val redirecting: Endpoint) : Http11NioProtocol(redirecting) {
    constructor() : this(Endpoint())

    /** HTTP 포트에서 TLS 접속을 받아 넘길 때 쓴다. null이면 넘기지 않는다. */
    var tlsRedirectContext: SSLContext?
        get() = redirecting.tlsRedirectContext
        set(value) {
            redirecting.tlsRedirectContext = value
        }

    private class Endpoint : NioEndpoint() {
        var tlsRedirectContext: SSLContext? = null
        private val tlsRedirectSlots = Semaphore(MAX_TLS_REDIRECTS)

        override fun createChannel(buffer: SocketBufferHandler): NioChannel {
            if (isSSLEnabled) return HttpToHttpsChannel(buffer, this)
            val context = tlsRedirectContext ?: return super.createChannel(buffer)
            return HttpsToHttpChannel(buffer, context, tlsRedirectSlots)
        }
    }

    private companion object {
        /** 브라우저 하나가 한 주소에 여는 접속(6개)보다 넉넉하고, 작업 스레드(기본 200)에 비해 작게 둔다. */
        const val MAX_TLS_REDIRECTS = 8
    }
}
