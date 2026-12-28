package kr.co.securance.secuhub.web.net

import jakarta.servlet.ServletContext
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory
import org.springframework.boot.web.server.Ssl
import org.springframework.boot.web.server.WebServer
import org.springframework.boot.web.servlet.ServletContextInitializer
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** 실제 Tomcat을 띄워, 한 포트에서 설정과 다른 방식으로 들어온 접속이 올바른 주소로 넘어가는지 본다. */
class SchemeRedirectTest {
    private var server: WebServer? = null

    @AfterEach
    fun stop() {
        server?.stop()
    }

    private fun start(https: Boolean, enabled: Boolean = true, redirectCertificate: Boolean = true): Int {
        val factory = TomcatServletWebServerFactory(0)
        if (https) {
            factory.ssl = Ssl().apply {
                keyStore = keystore.toUri().toString()
                keyStorePassword = password
                keyStoreType = "PKCS12"
            }
        }
        SchemeRedirectCustomizer(
            enabled = enabled,
            certificate = if (redirectCertificate && !https) certificate.toUri().toString() else "",
            privateKey = if (redirectCertificate && !https) privateKey.toUri().toString() else "",
        ).customize(factory)
        val echo = ServletContextInitializer { context: ServletContext ->
            context.addServlet("echo", EchoServlet()).addMapping("/")
        }
        server = factory.getWebServer(echo).also { it.start() }
        return server!!.port
    }

    private class EchoServlet : HttpServlet() {
        override fun service(request: HttpServletRequest, response: HttpServletResponse) {
            val length = request.inputStream.readAllBytes().size
            response.contentType = "text/plain"
            response.writer.print("${request.scheme} ${request.isSecure} $length")
        }
    }

    private fun plain(port: Int) = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }

    private fun tls(port: Int): Socket = trusting.socketFactory.createSocket("127.0.0.1", port).apply { soTimeout = 10_000 }

    private fun request(path: String, port: Int, close: Boolean = true) =
        "GET $path HTTP/1.1\r\nHost: localhost:$port\r\n${if (close) "Connection: close\r\n" else ""}\r\n"

    private fun Socket.send(text: String) {
        getOutputStream().write(text.toByteArray())
        getOutputStream().flush()
    }

    private fun InputStream.text() = String(readAllBytes())

    private fun exchange(socket: Socket, request: String): String = socket.use {
        it.send(request)
        it.getInputStream().text()
    }

    @Test
    fun `HTTPS 서버에서 https 요청은 그대로 처리한다`() {
        val port = start(https = true)

        val response = exchange(tls(port), request("/", port))

        assertTrue(response.startsWith("HTTP/1.1 200"), response)
        assertTrue(response.endsWith("https true 0"), response)
    }

    @Test
    fun `HTTPS 서버에 http로 오면 경로와 쿼리를 유지해 https로 넘긴다`() {
        val port = start(https = true)

        val response = exchange(plain(port), request("/gate/list?page=2&q=%EA%B0%80", port))

        assertTrue(response.startsWith("HTTP/1.1 307"), response)
        assertTrue("\r\nLocation: https://localhost:$port/gate/list?page=2&q=%EA%B0%80\r\n" in response, response)
    }

    @Test
    fun `요청 헤더가 나눠서 도착해도 넘긴다`() {
        val port = start(https = true)

        val response = plain(port).use {
            it.send("GET /a HTTP/1.1\r\n")
            Thread.sleep(200)
            it.send("Host: localhost:$port\r\n\r\n")
            it.getInputStream().text()
        }

        assertTrue("\r\nLocation: https://localhost:$port/a\r\n" in response, response)
    }

    @Test
    fun `Host가 없거나 이상하면 넘기지 않고 400`() {
        val port = start(https = true)

        val missing = exchange(plain(port), "GET / HTTP/1.1\r\n\r\n")
        val strange = exchange(plain(port), "GET / HTTP/1.1\r\nHost: a b/@evil\r\n\r\n")

        assertTrue(missing.startsWith("HTTP/1.1 400"), missing)
        assertTrue(strange.startsWith("HTTP/1.1 400"), strange)
    }

    @Test
    fun `끄면 HTTPS 서버의 http 요청은 기존처럼 400`() {
        val port = start(https = true, enabled = false)

        val response = exchange(plain(port), request("/", port))

        assertTrue(response.startsWith("HTTP/1.1 400"), response)
    }

    @Test
    fun `HTTP 서버에서 http 요청은 본문까지 그대로 처리한다`() {
        val port = start(https = false)
        val body = "a".repeat(200_000)

        val response = exchange(
            plain(port),
            "POST / HTTP/1.1\r\nHost: localhost:$port\r\nConnection: close\r\nContent-Type: text/plain\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body",
        )

        assertTrue(response.startsWith("HTTP/1.1 200"), response)
        assertTrue(response.endsWith("http false ${body.length}"), response)
    }

    @Test
    fun `HTTP 서버의 연결 재사용이 유지된다`() {
        val port = start(https = false)

        val response = plain(port).use {
            it.send(request("/", port, close = false))
            Thread.sleep(200)
            it.send(request("/", port))
            it.getInputStream().text()
        }

        assertEquals(2, Regex("HTTP/1.1 200").findAll(response).count(), response)
    }

    @Test
    fun `HTTP 서버에 https로 오면 경로와 쿼리를 유지해 http로 넘긴다`() {
        val port = start(https = false)

        repeat(3) {
            val response = exchange(tls(port), request("/dashboard?x=1", port))

            assertTrue(response.startsWith("HTTP/1.1 307"), response)
            assertTrue("\r\nLocation: http://localhost:$port/dashboard?x=1\r\n" in response, response)
        }
    }

    @Test
    fun `멈춘 TLS 접속이 몰려도 전환이 붙잡는 스레드 수는 제한된다`() {
        val port = start(https = false)
        // TLS 시작 바이트만 보내고 멈춘 접속. 자리를 차지한 것은 시간 초과까지 열려 있다.
        val stalled = List(20) {
            plain(port).apply {
                getOutputStream().write(byteArrayOf(0x16, 0x03, 0x01))
                getOutputStream().flush()
                soTimeout = 100 // 순서대로 확인하므로, 전부 더해도 서버의 시간 초과보다 짧아야 한다.
            }
        }
        try {
            Thread.sleep(300)
            val held = stalled.count { socket ->
                try {
                    socket.getInputStream().read() != -1
                } catch (e: SocketTimeoutException) {
                    true
                } catch (e: IOException) {
                    false
                }
            }

            assertEquals(8, held)
            assertTrue(exchange(plain(port), request("/", port)).startsWith("HTTP/1.1 200"))
        } finally {
            stalled.forEach { it.close() }
        }
    }

    @Test
    fun `HTTP 서버에 인증서가 없으면 http만 처리한다`() {
        val port = start(https = false, redirectCertificate = false)

        val response = exchange(plain(port), request("/", port))

        assertTrue(response.startsWith("HTTP/1.1 200"), response)
    }

    companion object {
        @TempDir
        @JvmStatic
        lateinit var directory: Path

        private val password = UUID.randomUUID().toString()
        private lateinit var keystore: Path
        private lateinit var certificate: Path
        private lateinit var privateKey: Path
        private lateinit var trusting: SSLContext

        /** 키를 저장소에 두지 않도록 시험할 때마다 자체 서명 인증서를 만든다. */
        @BeforeAll
        @JvmStatic
        fun createCertificate() {
            keystore = directory.resolve("test.p12")
            val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
            val exit = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-storetype", "PKCS12", "-keystore", keystore.toString(), "-storepass", password,
            ).inheritIO().start().waitFor()
            assertEquals(0, exit)

            val store = KeyStore.getInstance("PKCS12")
            Files.newInputStream(keystore).use { store.load(it, password.toCharArray()) }
            certificate = pem("server.crt", "CERTIFICATE", store.getCertificate("test").encoded)
            privateKey = pem("server.key", "PRIVATE KEY", store.getKey("test", password.toCharArray()).encoded)

            val trusted = KeyStore.getInstance("PKCS12").apply {
                load(null)
                setCertificateEntry("test", store.getCertificate("test"))
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
            trusting = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        }

        private fun pem(name: String, type: String, bytes: ByteArray): Path {
            val encoded = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes)
            return Files.writeString(directory.resolve(name), "-----BEGIN $type-----\n$encoded\n-----END $type-----\n")
        }
    }
}
