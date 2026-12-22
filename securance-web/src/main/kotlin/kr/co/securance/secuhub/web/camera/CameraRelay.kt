package kr.co.securance.secuhub.web.camera

import jakarta.annotation.PreDestroy
import kr.co.securance.secuhub.web.gate.CameraAddressService
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.EventListener
import org.springframework.http.HttpStatus
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** `securance.camera.*` 설정. */
@ConfigurationProperties("securance.camera")
data class CameraRelaySettings(
    /** ffmpeg 5 이상 실행 파일. PATH에 없으면 전체 경로를 적는다. */
    val ffmpegPath: String = "ffmpeg",
    /** 영상마다 ffmpeg 프로세스와 요청 스레드를 하나씩 쓰므로 상한을 둔다. */
    val maxStreams: Int = 8,
    /** 한 사람이 창을 여러 개 열어 전체 자리를 차지하지 않게 한다. */
    val maxStreamsPerUser: Int = 4,
    val fps: Int = 10,
    val maxWidth: Int = 960,
    val startTimeoutSeconds: Long = 30,
)

class CameraStreamException(val status: HttpStatus, override val message: String) : RuntimeException(message)

fun interface CameraProcessLauncher {
    fun launch(command: List<String>): Process
}

private const val IO_TIMEOUT_MICROS = "10000000"
private const val PROTOCOLS = "rtsp,rtp,udp,tcp,tls,http,https,httpproxy,crypto,srtp"

// HTTP 입력의 응답(SDP 등)이 프록시를 거치지 않는 rtp·udp 주소를 열게 하지 않는다. tcp는 http·tls의 바탕이다.
private const val HTTP_PROTOCOLS = "tcp,tls,http,https,httpproxy,crypto"

private fun isHttpAddress(address: String) =
    address.startsWith("http://", ignoreCase = true) || address.startsWith("https://", ignoreCase = true)

/**
 * `-http_proxy` 옵션은 ffmpeg가 안에서 다시 여는 입력(ffconcat 목록 등)에 전달되지 않아, 같은 값을
 * 환경변수 `http_proxy`로도 준다. `no_proxy`가 있으면 그 대상은 프록시를 건너뛰므로 지우고 띄운다.
 */
fun startFfmpeg(command: List<String>): Process {
    val builder = ProcessBuilder(command)
    val environment = builder.environment()
    environment.keys.removeIf { it.equals("no_proxy", ignoreCase = true) }
    val option = command.indexOf("-http_proxy")
    if (option >= 0) environment["http_proxy"] = command[option + 1]
    // stderr를 읽지 않으면 버퍼가 차서 ffmpeg가 멈춘다. 주소가 찍힐 수 있어 로그로도 옮기지 않는다.
    return builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
}

/** RTSP/HTTP 주소를 브라우저가 읽을 수 있는 MJPEG(multipart)로 바꾸는 ffmpeg 명령. */
fun ffmpegCommand(settings: CameraRelaySettings, address: String, proxy: String? = null): List<String> {
    val input = if (address.startsWith("rtsp", ignoreCase = true)) {
        // 사설망 카메라는 UDP가 막히거나 깨지는 경우가 많아 TCP로 받는다.
        listOf("-rtsp_transport", "tcp", "-timeout", IO_TIMEOUT_MICROS)
    } else {
        // http(s)는 파일일 수 있어, -re가 없으면 빨리감기처럼 내려온다.
        listOfNotNull("-rw_timeout", IO_TIMEOUT_MICROS, "-re") + proxy?.let { listOf("-http_proxy", it) }.orEmpty()
    }
    val protocols = if (isHttpAddress(address)) HTTP_PROTOCOLS else PROTOCOLS
    return listOf(settings.ffmpegPath, "-hide_banner", "-loglevel", "error", "-nostdin", "-protocol_whitelist", protocols) +
        input +
        listOf(
            "-i", address,
            "-an",
            "-vf", "fps=${settings.fps},scale='min(${settings.maxWidth},iw)':-2",
            "-q:v", "5",
            "-f", "mpjpeg",
            "-boundary_tag", "ffmpeg",
            "pipe:1",
        )
}

class CameraRelay(
    private val settings: CameraRelaySettings,
    /** HLS 마스터 주소를 영상 주소로 바꾼다. 둘째 인자는 재생목록을 읽을 때 거칠 프록시. */
    private val resolve: (String, String?) -> String = { address, _ -> address },
    /** HTTP(S) 영상 하나가 거쳐 갈 프록시를 등록한 주소로 만든다. */
    private val proxyFor: (String) -> CameraProxy = { CameraProxy(it) },
    private val launcher: CameraProcessLauncher,
) {
    private val logger = LoggerFactory.getLogger(CameraRelay::class.java)
    private val slots = Semaphore(settings.maxStreams)
    private val active = ConcurrentHashMap.newKeySet<Process>()
    private val viewers = ConcurrentHashMap<String, Int>()
    private val watchdog = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "camera-watchdog").apply { isDaemon = true }
    }

    /** 첫 영상이 나올 때까지 기다린다 — 응답 헤더를 보내기 전에 실패를 상태 코드로 알리기 위해서다. */
    fun open(address: String, viewer: String? = null): CameraStream {
        // 원본 시스템이 남긴 값이 로컬 파일 등을 가리킬 수 있어 저장할 때와 같은 규칙을 다시 적용한다.
        val valid = runCatching { CameraAddressService.normalize(address) }.getOrNull()
        if (valid == null || valid == CameraAddressService.UNSET) {
            throw CameraStreamException(HttpStatus.BAD_GATEWAY, "카메라 주소 형식이 올바르지 않습니다.")
        }
        if (viewer != null && !reserve(viewer)) {
            throw CameraStreamException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "한 사용자가 동시에 볼 수 있는 영상 수(${settings.maxStreamsPerUser})를 넘었습니다. 다른 영상을 닫고 다시 시도하세요.",
            )
        }
        if (!slots.tryAcquire()) {
            leave(viewer)
            throw CameraStreamException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "동시에 볼 수 있는 영상 수를 넘었습니다. 다른 영상을 닫고 다시 시도하세요.",
            )
        }
        var process: Process? = null
        var proxy: CameraProxy? = null
        try {
            // 내부 주소 허용 여부는 재생목록에서 고른 주소가 아니라 관리자가 등록한 주소로 정한다.
            if (isHttpAddress(valid)) proxy = proxyFor(valid)
            val started = launch(resolve(valid, proxy?.url), proxy?.url)
            process = started
            active.add(started)
            val timeout = watchdog.schedule({ started.destroyForcibly() }, settings.startTimeoutSeconds, TimeUnit.SECONDS)
            val buffer = ByteArray(BUFFER_SIZE)
            val count = try {
                started.inputStream.read(buffer)
            } catch (ex: IOException) {
                -1
            } finally {
                timeout.cancel(false)
            }
            if (count < 0) {
                throw CameraStreamException(HttpStatus.BAD_GATEWAY, "카메라에 연결하지 못했습니다. 주소와 카메라 상태를 확인하세요.")
            }
            return CameraStream(started, buffer.copyOf(count), viewer, proxy)
        } catch (ex: Throwable) {
            release(process, viewer, proxy)
            throw ex
        }
    }

    /** ffmpeg를 쓸 수 없는 이유. 문제가 없거나 버전을 알 수 없으면 null. */
    fun ffmpegProblem(): String? {
        val banner = try {
            val process = launcher.launch(listOf(settings.ffmpegPath, "-version"))
            // 끝나기를 먼저 기다리면 출력이 파이프를 채워 멈출 수 있고, 다 읽으려 하면 끝나지 않는 실행 파일에
            // 기동이 묶인다. 버전이 든 앞부분만 읽고, 아무것도 내지 않으면 제한 시간에 끝낸다.
            val timeout = watchdog.schedule({ process.destroyForcibly() }, VERSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            try {
                String(process.inputStream.readNBytes(BANNER_BYTES))
            } finally {
                timeout.cancel(false)
                process.destroyForcibly()
            }
        } catch (ex: IOException) {
            return "ffmpeg를 실행할 수 없어 카메라 영상을 볼 수 없습니다. " +
                "securance.camera.ffmpeg-path를 확인하세요: ${settings.ffmpegPath}"
        }
        val major = Regex("^ffmpeg version n?(\\d+)\\.").find(banner)?.groupValues?.get(1)?.toInt()
        return major?.takeIf { it < MIN_MAJOR }?.let { "ffmpeg $MIN_MAJOR 이상이 필요합니다. 설치된 버전: $it" }
    }

    // 서비스 계정은 PATH가 달라 설치해 둔 ffmpeg를 못 찾을 수 있다. 첫 시청이 실패하기 전에 알린다.
    @EventListener(ApplicationReadyEvent::class)
    fun warnIfFfmpegUnusable() {
        ffmpegProblem()?.let { logger.warn(it) }
    }

    // 주소에 계정이 들어 있을 수 있어 명령줄은 로그에 남기지 않는다.
    private fun launch(address: String, proxy: String?): Process = try {
        launcher.launch(ffmpegCommand(settings, address, proxy))
    } catch (ex: IOException) {
        logger.error("ffmpeg를 실행하지 못했습니다. securance.camera.ffmpeg-path를 확인하세요: {}", settings.ffmpegPath)
        throw CameraStreamException(HttpStatus.SERVICE_UNAVAILABLE, "서버에서 ffmpeg를 실행하지 못했습니다. 관리자에게 문의하세요.")
    }

    private fun reserve(viewer: String): Boolean {
        var reserved = false
        viewers.compute(viewer) { _, count ->
            val open = count ?: 0
            reserved = open < settings.maxStreamsPerUser
            if (reserved) open + 1 else count
        }
        return reserved
    }

    private fun leave(viewer: String?) {
        viewer?.let { viewers.computeIfPresent(it) { _, count -> if (count > 1) count - 1 else null } }
    }

    private fun release(process: Process?, viewer: String?, proxy: CameraProxy?) {
        process?.let {
            it.destroyForcibly()
            active.remove(it)
        }
        proxy?.close()
        slots.release()
        leave(viewer)
    }

    // 영상 요청은 스스로 끝나지 않는다. 빈 소멸(@PreDestroy)은 graceful shutdown이 요청을 다 기다린 뒤라,
    // 그보다 먼저 오는 종료 이벤트에서 ffmpeg를 끝내야 서버가 바로 내려간다.
    @EventListener(ContextClosedEvent::class)
    @PreDestroy
    fun shutdown() {
        active.forEach { it.destroyForcibly() }
        watchdog.shutdownNow()
    }

    inner class CameraStream(
        private val process: Process,
        private val first: ByteArray,
        private val viewer: String?,
        private val proxy: CameraProxy?,
    ) : AutoCloseable {
        private val closed = AtomicBoolean()

        /** 카메라가 끊기거나 [allowed]가 거짓이 되면 돌아오고, 시청자가 떠나면 [IOException]이 난다. */
        fun copyTo(out: OutputStream, allowed: () -> Boolean = { true }) {
            if (!allowed()) return
            out.write(first)
            out.flush()
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val count = process.inputStream.read(buffer)
                if (count < 0 || !allowed()) return
                out.write(buffer, 0, count)
                out.flush()
            }
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) release(process, viewer, proxy)
        }
    }

    private companion object {
        const val BUFFER_SIZE = 16 * 1024
        const val MIN_MAJOR = 5
        const val VERSION_TIMEOUT_SECONDS = 10L
        const val BANNER_BYTES = 128
    }
}

@Configuration
@EnableConfigurationProperties(CameraRelaySettings::class)
class CameraRelayConfig {
    @Bean
    fun cameraRelay(settings: CameraRelaySettings) =
        CameraRelay(settings, { address, proxy -> HlsPlaylist.resolve(address, proxy) }, launcher = ::startFfmpeg)
}
