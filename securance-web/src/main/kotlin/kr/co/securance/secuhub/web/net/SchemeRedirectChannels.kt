package kr.co.securance.secuhub.web.net

import org.apache.tomcat.util.net.NioChannel
import org.apache.tomcat.util.net.NioEndpoint
import org.apache.tomcat.util.net.SecureNioChannel
import org.apache.tomcat.util.net.SocketBufferHandler
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.Semaphore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

/** TLS 연결의 첫 바이트(handshake 레코드). HTTP 요청은 영문 메서드로 시작하므로 겹치지 않는다. */
private const val TLS_HANDSHAKE: Byte = 0x16

private const val TIMEOUT_MILLIS = 3_000L

private fun ByteBuffer.writtenText(): String {
    val copy = duplicate().flip()
    val bytes = ByteArray(minOf(copy.remaining(), RedirectResponse.MAX_HEAD_BYTES))
    copy.get(bytes)
    return String(bytes, Charsets.ISO_8859_1)
}

/** HTTPS 포트에 들어온 평문 HTTP를 https 주소로 넘긴다. TLS 접속은 Tomcat 그대로 처리한다. */
internal class HttpToHttpsChannel(buffer: SocketBufferHandler, endpoint: NioEndpoint) :
    SecureNioChannel(buffer, endpoint) {

    override fun processSNI(): Int {
        if (sc.read(netInBuffer) == -1) return -1
        if (netInBuffer.position() == 0) return SelectionKey.OP_READ
        if (netInBuffer.get(0) == TLS_HANDSHAKE) return super.processSNI()

        val head = netInBuffer.writtenText()
        if (!RedirectResponse.isComplete(head) && head.length < RedirectResponse.MAX_HEAD_BYTES) {
            return SelectionKey.OP_READ
        }
        val response = ByteBuffer.wrap(RedirectResponse.of(head, "https"))
        // 수백 바이트라 비어 있는 송신 버퍼에 한 번에 들어간다. 못 쓰면 기다리지 않고 끊는다.
        while (response.hasRemaining() && sc.write(response) > 0) Unit
        sc.shutdownOutput()
        return -1
    }
}

/** HTTP 포트에 들어온 TLS 접속을 http 주소로 넘긴다. 평문 접속은 Tomcat 그대로 처리한다. */
internal class HttpsToHttpChannel(
    buffer: SocketBufferHandler,
    private val sslContext: SSLContext,
    private val slots: Semaphore,
) : NioChannel(buffer) {

    private var checked = false

    override fun reset(channel: SocketChannel, wrapper: NioEndpoint.NioSocketWrapper) {
        super.reset(channel, wrapper)
        checked = false
    }

    override fun isHandshakeComplete(): Boolean = checked

    override fun handshake(read: Boolean, write: Boolean): Int {
        // 여기서 읽은 평문은 Tomcat이 소켓보다 먼저 비우는 읽기 버퍼에 그대로 남긴다.
        bufHandler.configureReadBufferForWrite()
        val input = bufHandler.readBuffer
        if (sc.read(input) == -1) return -1
        if (input.position() == 0) return SelectionKey.OP_READ
        if (input.get(0) != TLS_HANDSHAKE) {
            checked = true
            return 0
        }
        // 전환 응답은 작업 스레드를 붙잡는다. 느린 접속이 몰려 화면 요청까지 막지 않도록 넘치면 바로 끊는다.
        if (!slots.tryAcquire()) return -1
        try {
            val received = ByteArray(input.position())
            input.duplicate().flip().get(received)
            TlsRedirect(sc, sslContext.createSSLEngine().apply { useClientMode = false }).run(received)
        } finally {
            slots.release()
        }
        return -1
    }
}

/** 요청 한 개를 TLS로 받아 http 주소를 알려 주고 끝낸다. 느린 상대는 [TIMEOUT_MILLIS] 뒤에 끊는다. */
private class TlsRedirect(private val channel: SocketChannel, private val engine: SSLEngine) {
    private val deadline = System.currentTimeMillis() + TIMEOUT_MILLIS
    private var netIn = ByteBuffer.allocate(engine.session.packetBufferSize * 2)
    private val netOut = ByteBuffer.allocate(engine.session.packetBufferSize * 2)
    private val appIn = ByteBuffer.allocate(engine.session.applicationBufferSize * 2)

    fun run(received: ByteArray) {
        Selector.open().use { selector ->
            val key = channel.register(selector, SelectionKey.OP_READ)
            try {
                netIn.put(received)
                engine.beginHandshake()
                val head = readHead(selector, key) ?: return
                send(selector, key, ByteBuffer.wrap(RedirectResponse.of(head, "http")))
                engine.closeOutbound()
                send(selector, key, ByteBuffer.allocate(0))
                channel.shutdownOutput()
            } finally {
                key.cancel()
            }
        }
    }

    private fun readHead(selector: Selector, key: SelectionKey): String? {
        var needsBytes = false
        while (System.currentTimeMillis() < deadline) {
            if (needsBytes) {
                await(selector, key, SelectionKey.OP_READ)
                if (channel.read(netIn) == -1) return null
                needsBytes = false
            }
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_TASK -> generateSequence { engine.delegatedTask }.forEach { it.run() }
                HandshakeStatus.NEED_WRAP -> send(selector, key, ByteBuffer.allocate(0))
                else -> {
                    netIn.flip()
                    val result = engine.unwrap(netIn, appIn)
                    netIn.compact()
                    when (result.status) {
                        Status.BUFFER_UNDERFLOW -> needsBytes = true
                        Status.CLOSED, Status.BUFFER_OVERFLOW -> return null
                        else -> Unit
                    }
                    val head = appIn.writtenText()
                    if (RedirectResponse.isComplete(head)) return head
                    if (head.length >= RedirectResponse.MAX_HEAD_BYTES) return null
                }
            }
        }
        return null
    }

    private fun send(selector: Selector, key: SelectionKey, data: ByteBuffer) {
        do {
            netOut.clear()
            val result = engine.wrap(data, netOut)
            netOut.flip()
            while (netOut.hasRemaining()) {
                if (channel.write(netOut) == 0) await(selector, key, SelectionKey.OP_WRITE)
            }
        } while (data.hasRemaining() && result.status == Status.OK)
    }

    private fun await(selector: Selector, key: SelectionKey, operation: Int) {
        key.interestOps(operation)
        selector.selectedKeys().clear()
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0 || selector.select(remaining) == 0) throw IOException("TLS 전환 응답 시간 초과")
    }
}
