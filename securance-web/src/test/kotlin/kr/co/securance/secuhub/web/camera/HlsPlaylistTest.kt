package kr.co.securance.secuhub.web.camera

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class HlsPlaylistTest {
    private val master = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio1",URI="audio.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2"
        audio_only.m3u8
        #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=100,BANDWIDTH=3130000,RESOLUTION=960x540
        high.m3u8
        #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=900,BANDWIDTH=800000,CODECS="mp4a.40.2,avc1.64001f"
        low.m3u8
    """.trimIndent().replace("\n", "\r\n")

    private fun pick(text: String, base: String) = HlsPlaylist.pickVariant(text, URI(base))

    @Test
    fun `소리만 있는 항목은 빼고 가장 가벼운 영상을 고른다`() {
        assertEquals("https://host/test/low.m3u8", pick(master, "https://host/test/blender.m3u8"))
    }

    @Test
    fun `마스터가 아니면 고르지 않는다`() {
        assertNull(pick("#EXTM3U\n#EXTINF:4,\nseg1.ts\n", "https://host/live.m3u8"))
    }

    @Test
    fun `토큰과 계정은 같은 서버의 영상 주소에만 잇는다`() {
        val one = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1x1\n"

        assertEquals(
            "https://u:p%40w@host/a/v.m3u8?token=1",
            pick(one + "v.m3u8", "https://u:p%40w@host/a/m.m3u8?token=1"),
        )
        assertEquals("https://other/v.m3u8", pick(one + "https://other/v.m3u8", "https://u:p@host/m.m3u8?token=1"))
    }

    @Test
    fun `http가 아닌 영상 주소는 고르지 않는다`() {
        assertNull(pick("#EXT-X-STREAM-INF:BANDWIDTH=1\nfile:///etc/passwd\n", "https://host/m.m3u8"))
    }

    @Test
    fun `계정이 든 마스터 주소는 인증해서 읽고 영상 주소를 돌려준다`() {
        var authorization: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/m.m3u8") { exchange ->
            authorization = exchange.requestHeaders.getFirst("Authorization")
            val body = master.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "127.0.0.1:${server.address.port}"

            assertEquals("http://admin:pw@$base/low.m3u8", HlsPlaylist.resolve("http://admin:pw@$base/m.m3u8"))
            assertEquals("Basic " + Base64.getEncoder().encodeToString("admin:pw".toByteArray()), authorization)
            // 읽지 못하면 원래 주소로 ffmpeg에 맡긴다.
            assertEquals("http://$base/none.m3u8", HlsPlaylist.resolve("http://$base/none.m3u8"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `재생목록이 아닌 주소는 그대로 둔다`() {
        assertEquals("rtsp://10.0.0.1/a.m3u8", HlsPlaylist.resolve("rtsp://10.0.0.1/a.m3u8"))
        assertEquals("http://10.0.0.1/a.mp4", HlsPlaylist.resolve("http://10.0.0.1/a.mp4"))
    }

    // 재생목록은 외부 서버가 만든다. 서버 자신이나 링크 로컬(클라우드 메타데이터)을 가리키게 두면 안 된다.
    @Test
    fun `바깥 재생목록이 서버 내부를 가리키면 거부한다`() {
        listOf("http://127.0.0.1:8080/a.m3u8", "http://169.254.169.254/x", "http://[::1]/a", "http://0.0.0.0/a").forEach {
            assertFailsWith<CameraStreamException>(it) { pick("#EXT-X-STREAM-INF:BANDWIDTH=1\n$it\n", "http://203.0.113.5/m.m3u8") }
        }
    }

    @Test
    fun `허용되는 영상 주소가 있으면 내부 주소만 건너뛴다`() {
        val text = "#EXT-X-STREAM-INF:BANDWIDTH=1\nhttp://127.0.0.1/a.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nok.m3u8\n"

        assertEquals("http://203.0.113.5/ok.m3u8", pick(text, "http://203.0.113.5/m.m3u8"))
    }

    // 같은 서버에서 다시 내보내는 구성(로컬 중계기)은 계속 쓸 수 있어야 한다.
    @Test
    fun `등록한 주소가 서버 내부면 내부 영상 주소를 허용한다`() {
        assertEquals("http://127.0.0.1:81/a.m3u8", pick("#EXT-X-STREAM-INF:BANDWIDTH=1\nhttp://127.0.0.1:81/a.m3u8\n", "http://127.0.0.1/m.m3u8"))
    }

    @Test
    fun `내부 주소 예외는 등록한 호스트에만, 직접 적은 주소에만 적용한다`() {
        val toInternal = "#EXT-X-STREAM-INF:BANDWIDTH=1\nhttp://127.0.0.2/a.m3u8\n"

        assertFailsWith<CameraStreamException> { pick(toInternal, "http://127.0.0.1/m.m3u8") }
        assertFailsWith<CameraStreamException> {
            HlsPlaylist.pickVariant(toInternal, URI("http://camera.test/m.m3u8")) { true }
        }
        // 내부로 풀리는 이름은 읽으러 가지도 않는다.
        assertFailsWith<CameraStreamException> { HlsPlaylist.resolve("http://camera.test/m.m3u8") { true } }
    }

    // 검사한 뒤 DNS 답이 바뀔 수 있다(재바인딩). 재생목록도 접속하는 순간에 검사하는 프록시로 읽는다.
    @Test
    fun `재생목록은 프록시를 거쳐 읽는다`() {
        var hits = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/m.m3u8") { exchange ->
            hits++
            val body = master.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            // 검사는 통과했는데(isInternal = false) 접속할 때는 내부인 상황.
            CameraProxy("http://camera.test/", blocked = { true }).use { proxy ->
                assertEquals("$base/m.m3u8", HlsPlaylist.resolve("$base/m.m3u8", proxy.url) { false })
            }
            assertEquals(0, hits)

            CameraProxy("http://camera.test/", blocked = { false }).use { proxy ->
                assertEquals("$base/low.m3u8", HlsPlaylist.resolve("$base/m.m3u8", proxy.url) { false })
            }
            assertEquals(1, hits)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `마스터가 내부 주소로 넘기면 요청하지 않고 거부한다`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/m.m3u8") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.2:1/x.m3u8")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/moved.m3u8") { exchange ->
            exchange.responseHeaders.add("Location", "/list.m3u8")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/list.m3u8") { exchange ->
            val body = master.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"

            assertFailsWith<CameraStreamException> { HlsPlaylist.resolve("$base/m.m3u8") { it == "127.0.0.2" } }
            // 허용되는 리다이렉트는 따라가고, 상대 주소는 옮겨 간 위치를 기준으로 푼다.
            assertEquals("$base/low.m3u8", HlsPlaylist.resolve("$base/moved.m3u8"))
        } finally {
            server.stop(0)
        }
    }
}
