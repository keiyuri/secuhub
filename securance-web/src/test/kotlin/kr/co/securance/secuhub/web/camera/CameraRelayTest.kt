package kr.co.securance.secuhub.web.camera

import org.springframework.http.HttpStatus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FakeProcess(output: ByteArray) : Process() {
    var destroyed = false
        private set
    private val stdout = ByteArrayInputStream(output)
    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
    override fun getInputStream(): InputStream = stdout
    override fun getErrorStream(): InputStream = InputStream.nullInputStream()
    override fun waitFor(): Int = 0
    override fun exitValue(): Int = 0
    override fun destroy() {
        destroyed = true
    }
}

class CameraRelayTest {
    private val settings = CameraRelaySettings(maxStreams = 1)

    private fun relay(vararg processes: FakeProcess): CameraRelay {
        val queue = ArrayDeque(processes.toList())
        return CameraRelay(settings) { queue.removeFirst() }
    }

    // HTTP 영상의 접속은 모두 프록시를 거쳐야 하고, 그 응답이 프록시 밖의 프로토콜을 열 수 없어야 한다.
    @Test
    fun `http 영상에만 프록시를 붙이고 프로토콜을 좁힌다`() {
        val commands = mutableListOf<List<String>>()
        val relay = CameraRelay(CameraRelaySettings()) {
            commands.add(it)
            FakeProcess(byteArrayOf(1))
        }

        relay.open("http://10.0.0.1/live").close()
        relay.open("rtsp://10.0.0.1/live").close()

        val (http, rtsp) = commands
        assertTrue(http[http.indexOf("-http_proxy") + 1].startsWith("http://127.0.0.1:"))
        assertFalse("udp" in http[http.indexOf("-protocol_whitelist") + 1])
        assertFalse("-http_proxy" in rtsp)
        assertTrue("udp" in rtsp[rtsp.indexOf("-protocol_whitelist") + 1])
    }

    @Test
    fun `ffmpeg 출력을 그대로 흘려보내고 닫으면 프로세스를 끝낸다`() {
        val process = FakeProcess("--ffmpeg frame".toByteArray())
        val out = ByteArrayOutputStream()

        relay(process).open("rtsp://10.0.0.1/live").use { it.copyTo(out) }

        assertContentEquals("--ffmpeg frame".toByteArray(), out.toByteArray())
        assertTrue(process.destroyed)
    }

    @Test
    fun `출력 없이 끝나면 카메라 연결 실패다`() {
        val process = FakeProcess(ByteArray(0))

        val ex = assertFailsWith<CameraStreamException> { relay(process).open("rtsp://10.0.0.1/live") }

        assertEquals(HttpStatus.BAD_GATEWAY, ex.status)
        assertTrue(process.destroyed)
    }

    @Test
    fun `동시 영상 수를 넘기면 거부하고 닫으면 다시 연다`() {
        val relay = relay(FakeProcess(byteArrayOf(1)), FakeProcess(byteArrayOf(2)))
        val first = relay.open("rtsp://10.0.0.1/live")

        val ex = assertFailsWith<CameraStreamException> { relay.open("rtsp://10.0.0.1/live") }
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.status)

        first.close()
        first.close()
        relay.open("rtsp://10.0.0.1/live").close()
    }

    // 한 사람이 창을 여러 개 열어 다른 사람이 영상을 못 보게 되지 않게 한다.
    @Test
    fun `한 사용자가 열 수 있는 영상 수를 넘기면 거부한다`() {
        val relay = CameraRelay(CameraRelaySettings(maxStreams = 3, maxStreamsPerUser = 1)) { FakeProcess(byteArrayOf(1)) }
        val address = "rtsp://10.0.0.1/live"
        val first = relay.open(address, "kim")

        val ex = assertFailsWith<CameraStreamException> { relay.open(address, "kim") }
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.status)
        relay.open(address, "lee").close()

        first.close()
        relay.open(address, "kim").close()
    }

    @Test
    fun `열지 못한 영상은 사용자 몫에 남지 않는다`() {
        var output = ByteArray(0)
        val relay = CameraRelay(CameraRelaySettings(maxStreamsPerUser = 1)) { FakeProcess(output) }

        assertFailsWith<CameraStreamException> { relay.open("rtsp://10.0.0.1/live", "kim") }
        output = byteArrayOf(1)
        relay.open("rtsp://10.0.0.1/live", "kim").close()
    }

    @Test
    fun `ffmpeg가 없으면 안내하고 자리를 돌려놓는다`() {
        var calls = 0
        val relay = CameraRelay(settings) {
            calls++
            throw IOException("not found")
        }

        repeat(2) {
            val ex = assertFailsWith<CameraStreamException> { relay.open("rtsp://10.0.0.1/live") }
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.status)
        }
        assertEquals(2, calls)
    }

    @Test
    fun `허용하지 않는 주소는 ffmpeg에 넘기지 않는다`() {
        val process = FakeProcess(byteArrayOf(1))

        assertFailsWith<CameraStreamException> { relay(process).open("file:///etc/passwd") }
        assertFalse(process.destroyed)
    }

    @Test
    fun `재생목록에서 고른 주소를 ffmpeg에 넘긴다`() {
        var command = emptyList<String>()
        val relay = CameraRelay(settings, { _, _ -> "http://10.0.0.1/low.m3u8" }) {
            command = it
            FakeProcess(byteArrayOf(1))
        }

        relay.open("http://10.0.0.1/master.m3u8").close()

        assertEquals("http://10.0.0.1/low.m3u8", command[command.indexOf("-i") + 1])
    }

    @Test
    fun `RTSP는 TCP로 받고 http는 원래 속도로 읽는다`() {
        val rtsp = ffmpegCommand(settings, "rtsp://10.0.0.1/live")
        val http = ffmpegCommand(settings, "http://10.0.0.1/video.m3u8")

        assertEquals("tcp", rtsp[rtsp.indexOf("-rtsp_transport") + 1])
        assertEquals("rtsp://10.0.0.1/live", rtsp[rtsp.indexOf("-i") + 1])
        assertFalse("-re" in rtsp)
        assertTrue("-re" in http)
        assertFalse("-rtsp_transport" in http)
        // 재생목록이 서버 파일을 가리키지 못하게 file 프로토콜은 열지 않는다.
        assertFalse("file" in rtsp[rtsp.indexOf("-protocol_whitelist") + 1].split(","))
        assertEquals("pipe:1", rtsp.last())
    }

    // 서비스 계정의 PATH에는 사용자에게만 설치한 ffmpeg가 없다. 시청자가 누르기 전에 기동 로그로 알아야 한다.
    @Test
    fun `ffmpeg를 실행할 수 없으면 문제를 알린다`() {
        val relay = CameraRelay(settings) { throw IOException("not found") }

        assertTrue(relay.ffmpegProblem().orEmpty().contains("ffmpeg-path"))
    }

    // ffmpeg 4의 RTSP `-timeout`은 접속을 기다리는 서버 모드라 영상이 열리지 않는다.
    @Test
    fun `ffmpeg 5 미만이면 문제를 알린다`() {
        fun problem(banner: String) = CameraRelay(settings) { FakeProcess(banner.toByteArray()) }.ffmpegProblem()

        assertTrue(problem("ffmpeg version 4.4.2-0ubuntu Copyright").orEmpty().contains("4"))
        assertEquals(null, problem("ffmpeg version 9.0.2-essentials_build-www.gyan.dev Copyright"))
        assertEquals(null, problem("ffmpeg version n6.1 Copyright"))
        // 개발 빌드처럼 번호를 알 수 없으면 경고하지 않는다.
        assertEquals(null, problem("ffmpeg version N-112233-gabcdef Copyright"))
    }
}
