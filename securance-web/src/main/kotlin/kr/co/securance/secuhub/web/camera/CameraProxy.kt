package kr.co.securance.secuhub.web.camera

import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

private const val CONNECT_TIMEOUT_MILLIS = 10_000
private const val MAX_HEAD_BYTES = 16 * 1024

/**
 * 서버 자신(루프백·자기 인터페이스 주소)이나 링크 로컬(클라우드 메타데이터)인지.
 * 사설망은 카메라가 있는 곳이라 포함하지 않는다.
 */
fun isServerSide(address: InetAddress): Boolean =
    address.isLoopbackAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
        runCatching { NetworkInterface.getByInetAddress(address) != null }.getOrDefault(false)

private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

internal fun normalizeHost(host: String) = host.removeSurrounding("[", "]").trimEnd('.').lowercase()

/**
 * 서버 내부 접속 예외(로컬 중계기)를 줄 수 있는 표기인지. 이름은 DNS를 바꾸면 내부를 가리킬 수 있어
 * 직접 적은 IP와 localhost만 인정한다. 예외는 그 호스트에만 적용한다.
 */
internal fun isLiteralHost(host: String) = host == "localhost" || ':' in host || IPV4.matches(host)

private data class Target(val host: String, val port: Int, val path: String)

// URI 클래스는 밑줄이 든 호스트명이나 인코딩하지 않은 쿼리를 거부해, ffmpeg가 열던 카메라가 막힌다.
private fun parseTarget(authorityAndPath: String, defaultPort: Int): Target? {
    val end = authorityAndPath.indexOfAny(charArrayOf('/', '?')).takeIf { it >= 0 } ?: authorityAndPath.length
    val authority = authorityAndPath.substring(0, end).substringAfterLast('@')
    val path = authorityAndPath.substring(end).let { if (it.startsWith("/")) it else "/$it" }
    val bracketed = authority.startsWith("[")
    val host = if (bracketed) authority.substringAfter('[').substringBefore(']') else authority.substringBefore(':')
    val portText = (if (bracketed) authority.substringAfter(']') else authority.removePrefix(host)).removePrefix(":")
    val port = if (portText.isEmpty()) defaultPort else portText.toIntOrNull() ?: return null
    if (host.isEmpty() || port !in 1..65535) return null
    return Target(host, port, path)
}

/**
 * ffmpeg의 HTTP(S) 접속이 모두 거쳐 가는 영상 하나짜리 로컬 프록시.
 *
 * 리다이렉트와 HLS 조각 주소는 ffmpeg가 직접 따라가므로, 미리 검사한 주소와 실제 접속 주소가 다를 수 있다.
 * 그래서 접속하는 순간에 검사한다. [origin](관리자가 등록한 주소)에 서버 내부 IP나 localhost를 직접 적었으면
 * (로컬 중계기) 그 호스트로의 접속만 허용한다.
 */
class CameraProxy(
    origin: String,
    private val blocked: (InetAddress) -> Boolean = ::isServerSide,
    private val lookup: (String) -> Array<InetAddress> = InetAddress::getAllByName,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(CameraProxy::class.java)
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()

    private val trustedHost: String? = parseTarget(origin.substringAfter("://"), 80)?.host
        ?.let(::normalizeHost)
        ?.takeIf { host -> isLiteralHost(host) && runCatching { blocked(InetAddress.getByName(host)) }.getOrDefault(false) }

    val url = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true, name = "camera-proxy") {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (ex: IOException) {
                    break
                }
                thread(isDaemon = true, name = "camera-proxy-connection") { serve(client) }
            }
        }
    }

    private fun serve(client: Socket) {
        sockets.add(client)
        try {
            client.use { handle(it) }
        } catch (ex: IOException) {
            // 시청이 끝나거나 카메라가 끊으면 읽기·쓰기가 실패한다.
        } finally {
            sockets.remove(client)
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = CONNECT_TIMEOUT_MILLIS
        val lines = readHead(client.getInputStream()) ?: return
        client.soTimeout = 0
        val parts = lines.first().split(' ')
        val tunnel = parts.size == 3 && parts[0] == "CONNECT"
        val target = when {
            tunnel -> parseTarget(parts[1], 443)
            parts.size == 3 && parts[1].startsWith("http://", ignoreCase = true) -> parseTarget(parts[1].substring(7), 80)
            else -> null
        } ?: return respond(client, "400 Bad Request")

        // 한 번 푼 주소를 검사하고 그 주소로 접속한다 — 다시 풀면 다른 답(DNS 재바인딩)이 올 수 있다.
        val addresses = runCatching { lookup(target.host) }.getOrNull() ?: return respond(client, "502 Bad Gateway")
        if (addresses.any(blocked) && normalizeHost(target.host) != trustedHost) {
            logger.warn("카메라 영상이 허용되지 않는 서버 내부 주소를 가리켜 접속을 막았습니다: {}:{}", target.host, target.port)
            return respond(client, "403 Forbidden")
        }
        val upstream = connect(addresses, target.port) ?: return respond(client, "502 Bad Gateway")
        sockets.add(upstream)
        try {
            upstream.use {
                if (tunnel) {
                    respond(client, "200 Connection established", close = false)
                } else {
                    val headers = lines.drop(1).filterNot {
                        it.startsWith("Proxy-", ignoreCase = true) || it.startsWith("Connection:", ignoreCase = true)
                    }
                    // 연결을 재사용하면 다음 요청은 검사 없이 지나가므로 요청마다 새로 연결하게 한다.
                    val head = listOf("${parts[0]} ${target.path} ${parts[2]}") + headers + "Connection: close"
                    upstream.getOutputStream().write(head.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                }
                pipe(client, upstream)
            }
        } finally {
            sockets.remove(upstream)
        }
    }

    private fun readHead(input: InputStream): List<String>? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || head.length >= MAX_HEAD_BYTES) return null
            head.append(byte.toChar())
        }
        return head.toString().trimEnd().split("\r\n")
    }

    private fun connect(addresses: Array<InetAddress>, port: Int): Socket? = addresses.firstNotNullOfOrNull { address ->
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MILLIS)
            socket
        } catch (ex: IOException) {
            socket.close()
            null
        }
    }

    private fun pipe(client: Socket, upstream: Socket) {
        thread(isDaemon = true, name = "camera-proxy-upload") {
            runCatching { client.getInputStream().transferTo(upstream.getOutputStream()) }
            runCatching { upstream.close() }
        }
        upstream.getInputStream().transferTo(client.getOutputStream())
    }

    private fun respond(client: Socket, status: String, close: Boolean = true) {
        val headers = if (close) "Content-Length: 0\r\nConnection: close\r\n" else ""
        client.getOutputStream().write("HTTP/1.1 $status\r\n$headers\r\n".toByteArray())
    }

    override fun close() {
        server.close()
        sockets.forEach { runCatching { it.close() } }
    }
}
