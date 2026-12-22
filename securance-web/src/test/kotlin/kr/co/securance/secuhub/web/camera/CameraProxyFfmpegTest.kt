package kr.co.securance.secuhub.web.camera

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * ffmpeg가 정말 프록시를 거치는지는 실제 ffmpeg로만 알 수 있다. ffmpeg가 없으면 건너뛴다
 * (`SECURANCE_FFMPEG_PATH`로 지정).
 */
class CameraProxyFfmpegTest {
    private val ffmpeg = System.getenv("SECURANCE_FFMPEG_PATH") ?: "ffmpeg"
    private val resources = mutableListOf<AutoCloseable>()
    private val relay = CameraRelay(
        CameraRelaySettings(ffmpegPath = ffmpeg, startTimeoutSeconds = 20),
        proxyFor = { CameraProxy(it, secretOnly) },
        launcher = ::startFfmpeg,
    )

    @BeforeTest
    fun requireFfmpeg() {
        assumeTrue(runCatching { ProcessBuilder(ffmpeg, "-version").start().waitFor(10, TimeUnit.SECONDS) }.getOrDefault(false))
    }

    @AfterTest
    fun cleanUp() {
        resources.forEach { it.close() }
        relay.shutdown()
    }

    private fun <T : AutoCloseable> T.closing() = also { resources.add(it) }

    private fun clip(): ByteArray {
        val process = ProcessBuilder(
            ffmpeg, "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=160x120:rate=10", "-t", "2",
            "-c:v", "mpeg2video", "-f", "mpegts", "pipe:1",
        ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        return process.inputStream.readAllBytes()
    }

    private fun watch(address: String): Int {
        val out = ByteArrayOutputStream()
        relay.open(address).use { it.copyTo(out) }
        return out.size()
    }

    private fun playlist(segment: String) =
        "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n$segment\n#EXT-X-ENDLIST\n".toByteArray()

    @Test
    fun `허용되는 재생목록은 프록시를 거쳐 재생한다`() {
        val video = clip()
        val camera = FakeHttp("127.0.0.1") {
            it.reply(if (it.requestURI.path.endsWith(".ts")) video else playlist("seg.ts"))
        }.closing()

        assertTrue(watch("${camera.base}/live.m3u8") > 0)
        assertTrue(camera.hits.get() >= 2)
    }

    @Test
    fun `리다이렉트와 조각 주소로도 서버 내부에 접속하지 못한다`() {
        val video = clip()
        val secret = FakeHttp("127.0.0.2") { it.reply(video) }.closing()
        val camera = FakeHttp("127.0.0.1") {
            if (it.requestURI.path.endsWith(".m3u8")) {
                it.reply(playlist("${secret.base}/seg.ts"))
            } else {
                it.responseHeaders.add("Location", "${secret.base}/seg.ts")
                it.sendResponseHeaders(302, -1)
            }
        }.closing()

        assertFailsWith<CameraStreamException> { watch("${camera.base}/stream") }
        assertFailsWith<CameraStreamException> { watch("${camera.base}/live.m3u8") }

        assertEquals(0, secret.hits.get())
        assertTrue(camera.hits.get() >= 2)
    }

    // ffconcat처럼 ffmpeg가 안에서 다시 여는 형식에는 `-http_proxy` 옵션이 전달되지 않는다.
    @Test
    fun `카메라가 준 ffconcat 목록으로도 서버 내부에 접속하지 못한다`() {
        val video = clip()
        val secret = FakeHttp("127.0.0.2") { it.reply(video) }.closing()
        val camera = FakeHttp("127.0.0.1") {
            if (it.requestURI.path == "/next.ts") {
                it.responseHeaders.add("Location", "${secret.base}/seg.ts")
                it.sendResponseHeaders(302, -1)
            } else {
                it.reply("ffconcat version 1.0\nfile next.ts\n".toByteArray())
            }
        }.closing()

        assertFailsWith<CameraStreamException> { watch("${camera.base}/stream") }

        assertTrue(camera.hits.get() >= 2)
        assertEquals(0, secret.hits.get())
    }

    // IP 카메라는 Digest 인증을 쓴다. 프록시를 거쳐도 서명 대상이 카메라가 받는 경로와 같아야 한다.
    @Test
    fun `Digest 인증 카메라도 프록시를 거쳐 재생한다`() {
        val video = clip()
        var authorization = ""
        val camera = FakeHttp("127.0.0.1") {
            val header = it.requestHeaders.getFirst("Authorization")
            if (header == null) {
                it.responseHeaders.add("WWW-Authenticate", "Digest realm=\"cam\", nonce=\"abc\", qop=\"auth\"")
                it.sendResponseHeaders(401, -1)
            } else {
                authorization = header
                it.reply(video)
            }
        }.closing()

        assertTrue(watch("http://admin:pw@127.0.0.1:${camera.port}/live?ch=1") > 0)
        assertTrue("uri=\"/live?ch=1\"" in authorization, authorization)
    }

    // https는 CONNECT 터널이다. 터널도 같은 검사를 거쳐야 한다.
    @Test
    fun `https도 프록시를 거친다`() {
        fun listener(host: String, connections: AtomicInteger) =
            ServerSocket(0, 10, InetAddress.getByName(host)).also { server ->
                thread(isDaemon = true) {
                    runCatching {
                        while (true) server.accept().use { connections.incrementAndGet() }
                    }
                }
            }.closing()
        val allowed = AtomicInteger()
        val blocked = AtomicInteger()
        val camera = listener("127.0.0.1", allowed)
        val secret = listener("127.0.0.2", blocked)

        assertFailsWith<CameraStreamException> { watch("https://127.0.0.1:${camera.localPort}/live") }
        val redirect = FakeHttp("127.0.0.1") {
            it.responseHeaders.add("Location", "https://127.0.0.2:${secret.localPort}/x")
            it.sendResponseHeaders(302, -1)
        }.closing()
        assertFailsWith<CameraStreamException> { watch("${redirect.base}/live") }

        assertTrue(allowed.get() >= 1)
        assertEquals(0, blocked.get())
    }
}
