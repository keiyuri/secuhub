package kr.co.securance.secuhub.web.camera

import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Bean
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** 끊길 때까지 영상을 계속 내보내는 ffmpeg 흉내. */
private class EndlessProcess : Process() {
    @Volatile
    private var alive = true
    private val stdout = object : InputStream() {
        override fun read(): Int = if (alive) 0 else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!alive) return -1
            Thread.sleep(20)
            val count = minOf(len, 1024)
            b.fill(0, off, off + count)
            return count
        }
    }

    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
    override fun getInputStream(): InputStream = stdout
    override fun getErrorStream(): InputStream = InputStream.nullInputStream()
    override fun waitFor(): Int = 0
    override fun exitValue(): Int = 0
    override fun destroy() {
        alive = false
    }
}

@RestController
private class EndlessStreamController(private val relay: CameraRelay) {
    @GetMapping("/stream")
    fun stream(response: HttpServletResponse) {
        try {
            relay.open("rtsp://10.0.0.1/live").use { it.copyTo(response.outputStream) }
        } catch (ex: IOException) {
            // 시청자가 떠난 경우다.
        }
    }
}

// 같은 패키지의 다른 화면 테스트 설정과 겹치지 않게 @SpringBootConfiguration은 붙이지 않는다.
@EnableAutoConfiguration
private class ShutdownTestApp {
    @Bean
    fun cameraRelay() = CameraRelay(CameraRelaySettings()) { EndlessProcess() }

    @Bean
    fun controller(relay: CameraRelay) = EndlessStreamController(relay)

    @Bean
    fun openAll(http: HttpSecurity): SecurityFilterChain =
        http.authorizeHttpRequests { it.anyRequest().permitAll() }.build()
}

class CameraRelayShutdownTest {
    @Test
    fun `영상을 보는 중이어도 서버 종료가 밀리지 않는다`() {
        // 영상 요청은 스스로 끝나지 않아, graceful shutdown이 제한 시간을 다 기다리게 된다.
        val context = SpringApplicationBuilder(ShutdownTestApp::class.java)
            .run("--server.port=0", "--spring.lifecycle.timeout-per-shutdown-phase=8s")
        val port = context.environment.getProperty("local.server.port")
        val body = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://localhost:$port/stream")).build(),
            HttpResponse.BodyHandlers.ofInputStream(),
        ).body()
        body.read()

        val elapsed = measureTime { context.close() }
        body.close()

        assertTrue(elapsed < 4.seconds, "종료에 $elapsed 걸렸다")
    }
}
