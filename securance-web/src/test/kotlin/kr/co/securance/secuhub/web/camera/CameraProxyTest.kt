package kr.co.securance.secuhub.web.camera

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 시험 장비는 모두 루프백이라, 127.0.0.2만 "서버 내부"로 본다. */
internal val secretOnly: (InetAddress) -> Boolean = { it.hostAddress == "127.0.0.2" }

internal class FakeHttp(host: String, private val handler: (com.sun.net.httpserver.HttpExchange) -> Unit) : AutoCloseable {
    val hits = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress(host, 0), 0).apply {
        createContext("/") { exchange ->
            hits.incrementAndGet()
            handler(exchange)
            exchange.close()
        }
        start()
    }
    val base = "http://$host:${server.address.port}"
    val port = server.address.port
    override fun close() = server.stop(0)
}

internal fun com.sun.net.httpserver.HttpExchange.reply(body: ByteArray) {
    sendResponseHeaders(200, body.size.toLong())
    responseBody.write(body)
}

class CameraProxyTest {
    private val resources = mutableListOf<AutoCloseable>()

    private fun <T : AutoCloseable> T.closing() = also { resources.add(it) }

    @AfterTest
    fun cleanUp() = resources.forEach { it.close() }

    private fun proxy(origin: String, lookup: (String) -> Array<InetAddress> = InetAddress::getAllByName) =
        CameraProxy(origin, secretOnly, lookup).closing()

    private fun send(proxy: CameraProxy, request: String): String {
        val port = URI(proxy.url).port
        return Socket("127.0.0.1", port).use {
            it.soTimeout = 5000
            it.getOutputStream().write(request.toByteArray())
            String(it.getInputStream().readAllBytes())
        }
    }

    @Test
    fun `허용되는 목적지는 경로와 헤더를 그대로 넘긴다`() {
        var seen = ""
        val camera = FakeHttp("127.0.0.1") {
            seen = "${it.requestURI} ${it.requestHeaders.getFirst("Authorization")} ${it.requestHeaders.getFirst("Proxy-Connection")}"
            it.reply("video".toByteArray())
        }.closing()

        val reply = send(
            proxy("${camera.base}/live"),
            "GET ${camera.base}/live?token=1 HTTP/1.1\r\nHost: x\r\nAuthorization: Basic abc\r\nProxy-Connection: keep-alive\r\n\r\n",
        )

        assertTrue(reply.startsWith("HTTP/1.1 200"))
        assertTrue(reply.endsWith("video"))
        assertEquals("/live?token=1 Basic abc null", seen)
    }

    @Test
    fun `서버 내부 목적지는 접속하지 않고 거부한다`() {
        val secret = FakeHttp("127.0.0.2") { it.reply("secret".toByteArray()) }.closing()
        val proxy = proxy("http://127.0.0.1/live")

        assertTrue(send(proxy, "GET ${secret.base}/ HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertTrue(send(proxy, "CONNECT 127.0.0.2:${secret.port} HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertEquals(0, secret.hits.get())
    }

    // 이름을 검사한 뒤 다시 풀어 접속하면, 두 번째 답으로 내부 주소를 줄 수 있다(DNS 재바인딩).
    @Test
    fun `이름은 한 번만 풀고 검사한 주소로 접속한다`() {
        val camera = FakeHttp("127.0.0.1") { it.reply("video".toByteArray()) }.closing()
        var lookups = 0
        val proxy = proxy("http://127.0.0.1/live") {
            if (it != "rebind.test") return@proxy InetAddress.getAllByName(it)
            lookups++
            arrayOf(InetAddress.getByName(if (lookups == 1) "127.0.0.1" else "127.0.0.2"))
        }

        val reply = send(proxy, "GET http://rebind.test:${camera.port}/ HTTP/1.1\r\nHost: x\r\n\r\n")

        assertTrue(reply.endsWith("video"))
        assertEquals(1, lookups)
    }

    @Test
    fun `등록한 주소가 서버 내부면 내부 목적지를 허용한다`() {
        val secret = FakeHttp("127.0.0.2") { it.reply("relay".toByteArray()) }.closing()

        val reply = send(proxy("${secret.base}/live"), "GET ${secret.base}/live HTTP/1.1\r\nHost: x\r\n\r\n")

        assertTrue(reply.endsWith("relay"))
    }

    // 이름의 DNS를 바꿔 예외를 켤 수 없어야 한다.
    @Test
    fun `이름으로 등록한 주소는 내부로 풀려도 허용하지 않는다`() {
        val secret = FakeHttp("127.0.0.2") { it.reply("secret".toByteArray()) }.closing()
        val proxy = proxy("http://camera.test/live") { arrayOf(InetAddress.getByName("127.0.0.2")) }

        val reply = send(proxy, "GET http://camera.test:${secret.port}/ HTTP/1.1\r\nHost: x\r\n\r\n")

        assertTrue(reply.startsWith("HTTP/1.1 403"))
        assertEquals(0, secret.hits.get())
    }

    @Test
    fun `내부 주소 예외는 등록한 호스트에만 적용한다`() {
        val secret = FakeHttp("127.0.0.2") { it.reply("secret".toByteArray()) }.closing()
        val proxy = CameraProxy("http://127.0.0.3/live", { it.isLoopbackAddress }).closing()

        assertTrue(send(proxy, "GET ${secret.base}/ HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertEquals(0, secret.hits.get())
    }

    @Test
    fun `http 프록시 요청이 아니면 거부한다`() {
        assertTrue(send(proxy("http://127.0.0.1/"), "GET /local HTTP/1.1\r\nHost: x\r\n\r\n").startsWith("HTTP/1.1 400"))
    }

    @Test
    fun `닫으면 더 받지 않는다`() {
        val proxy = proxy("http://127.0.0.1/")
        proxy.close()

        assertFailsWith<java.io.IOException> { send(proxy, "GET http://127.0.0.1/ HTTP/1.1\r\n\r\n") }
    }

    @Test
    fun `서버 자신의 주소는 루프백이 아니어도 내부로 본다`() {
        val own = java.net.NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }

        if (own != null) assertTrue(isServerSide(own))
        assertTrue(isServerSide(InetAddress.getByName("169.254.169.254")))
        assertFalse(isServerSide(InetAddress.getByName("203.0.113.5")))
    }
}
