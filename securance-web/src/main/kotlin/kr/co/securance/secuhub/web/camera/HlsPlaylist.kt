package kr.co.securance.secuhub.web.camera

import org.springframework.http.HttpStatus
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * HLS 마스터 재생목록에서 영상 주소 하나를 고른다(`GateControl - Net10`의 `SR_C_HlsPlaylist`와 같은 규칙).
 * ffmpeg에 마스터를 그대로 주면 모든 화질을 읽느라 첫 화면이 시작 제한 시간을 넘긴다(실측: ireplay.tv 약 45초).
 */
object HlsPlaylist {
    private const val STREAM_TAG = "#EXT-X-STREAM-INF:"
    private const val MAX_BYTES = 256 * 1024
    private val TIMEOUT: Duration = Duration.ofSeconds(10)
    private val VIDEO_CODECS = listOf("avc", "hvc", "hev", "dvh", "vp0", "vp9", "av01", "mp4v")

    private const val MAX_REDIRECTS = 5

    // 리다이렉트는 목적지를 검사하고 따라가야 해서 클라이언트에 맡기지 않는다.
    private fun client(proxy: String?): HttpClient {
        val builder = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER)
        if (proxy != null) {
            val uri = URI(proxy)
            // HTTP/1.1로 고정하지 않으면 h2c 업그레이드 헤더가 프록시를 지나 카메라까지 간다.
            builder.proxy(ProxySelector.of(InetSocketAddress(uri.host, uri.port))).version(HttpClient.Version.HTTP_1_1)
        }
        return builder.build()
    }

    /**
     * 마스터면 영상 주소, 그 밖의 경우(읽기 실패 포함)는 [address] 그대로.
     * 재생목록이나 리다이렉트가 허용되지 않는 서버 내부 주소를 가리키면 [CameraStreamException]이 난다.
     * [proxy]를 주면 재생목록을 그 프록시([CameraProxy])로 읽는다.
     */
    fun resolve(address: String, proxy: String? = null, isInternal: (String) -> Boolean = ::isInternalHost): String {
        val uri = runCatching { URI(address) }.getOrNull() ?: return address
        if (!isHttp(uri) || uri.path?.endsWith(".m3u8", ignoreCase = true) != true) return address
        // 시청자가 기다리는 시간은 정해져 있어 리다이렉트를 여러 번 거쳐도 전체 시간은 늘리지 않는다.
        val deadline = System.nanoTime() + TIMEOUT.toNanos()
        // 이름이 서버 내부로 풀리면 읽으러 가지도 않는다.
        if (!allowed(uri, uri, isInternal)) reject()
        var current: URI = uri
        val client = client(proxy)
        repeat(MAX_REDIRECTS + 1) {
            val reply = runCatching { fetch(client, current, deadline) }.getOrNull() ?: return address
            val location = reply.location ?: return reply.body?.let { pickVariant(it, current, uri, isInternal) } ?: address
            // 계정을 실은 요청은 리다이렉트를 따르지 않는다 — 다른 서버로 계정이 새지 않게.
            if (uri.rawUserInfo != null) return address
            val next = runCatching { current.resolve(location) }.getOrNull()?.takeIf(::isHttp) ?: return address
            if (!allowed(next, uri, isInternal)) reject()
            if (current.scheme.equals("https", ignoreCase = true) && !next.scheme.equals("https", ignoreCase = true)) return address
            current = next
        }
        return address
    }

    private class Reply(val location: String?, val body: String?)

    private fun fetch(client: HttpClient, uri: URI, deadline: Long): Reply? {
        val userInfo = uri.rawUserInfo
        val builder = HttpRequest.newBuilder(if (userInfo == null) uri else URI(uri.toString().replaceFirst("$userInfo@", "")))
            .timeout(TIMEOUT)
        if (userInfo != null) {
            builder.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(uri.userInfo.toByteArray()))
        }
        // 헤더만 보내고 본문을 멈추는 서버에 묶이지 않게, 제한 시간이 지나면 본문 스트림을 닫는다.
        val body = AtomicReference<InputStream>()
        val result = client
            .sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
            .thenApplyAsync { response ->
                body.set(response.body())
                response.body().use { stream ->
                    when (response.statusCode()) {
                        200 -> Reply(null, String(stream.readNBytes(MAX_BYTES)))
                        301, 302, 303, 307, 308 -> response.headers().firstValue("Location").map { Reply(it, null) }.orElse(null)
                        else -> null
                    }
                }
            }
        return try {
            result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        } finally {
            if (!result.isDone) {
                result.cancel(true)
                body.get()?.close()
            }
        }
    }

    private fun isInternalHost(host: String): Boolean = runCatching {
        InetAddress.getAllByName(host).any(::isServerSide)
    }.getOrDefault(false)

    // 관리자가 내부 주소를 직접 등록했다면(로컬 중계기) 그 호스트는 쓸 수 있다.
    private fun allowed(target: URI, origin: URI, isInternal: (String) -> Boolean): Boolean {
        if (!isInternal(target.host)) return true
        val trusted = normalizeHost(origin.host)
        return isLiteralHost(trusted) && normalizeHost(target.host) == trusted && isInternal(origin.host)
    }

    private fun reject(): Nothing =
        throw CameraStreamException(HttpStatus.BAD_GATEWAY, "재생목록이 허용되지 않는 주소를 가리킵니다.")

    /** 영상이 있는 항목 중 대역폭이 가장 낮은 주소. 미리보기 화면은 작고 첫 화면이 빨라야 한다. */
    fun pickVariant(
        playlist: String,
        base: URI,
        origin: URI = base,
        isInternal: (String) -> Boolean = ::isInternalHost,
    ): String? {
        val lines = playlist.lines().map { it.trim() }
        var blocked = false
        val picked = lines.indices
            .filter { lines[it].startsWith(STREAM_TAG) && isVideo(lines[it]) }
            .mapNotNull { index ->
                val target = lines.drop(index + 1).firstOrNull { it.isNotEmpty() && (!it.startsWith("#") || it.startsWith(STREAM_TAG)) }
                if (target == null || target.startsWith(STREAM_TAG)) return@mapNotNull null
                val url = runCatching { base.resolve(target) }.getOrNull()?.takeIf(::isHttp) ?: return@mapNotNull null
                if (!allowed(url, origin, isInternal)) {
                    blocked = true
                    return@mapNotNull null
                }
                bandwidth(lines[index]) to carry(url, base)
            }
            .minByOrNull { it.first }
            ?.second
        // 고를 것이 없다고 마스터를 그대로 넘기면 ffmpeg가 막은 주소를 읽는다.
        if (picked == null && blocked) reject()
        return picked
    }

    private fun isHttp(uri: URI) = uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null

    // 해상도나 코덱 표기가 모두 없으면 판단할 수 없어 영상으로 본다. 코덱에 영상이 없으면 소리 전용이다.
    private fun isVideo(tag: String): Boolean {
        if ("RESOLUTION=" in tag) return true
        val codecs = Regex("CODECS=\"([^\"]*)").find(tag)?.groupValues?.get(1) ?: return true
        return codecs.split(',').any { codec -> VIDEO_CODECS.any { codec.trim().startsWith(it, ignoreCase = true) } }
    }

    private fun bandwidth(tag: String): Long =
        Regex("[:,]BANDWIDTH=(\\d+)").find(tag)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE

    // 상대 주소는 마스터의 쿼리(토큰)를, 절대 주소는 계정을 잃는다. 같은 서버일 때만 이어 준다.
    private fun carry(variant: URI, master: URI): String {
        var url = variant.toString()
        if (variant.scheme != master.scheme || !variant.host.equals(master.host, ignoreCase = true) || variant.port != master.port) {
            return url
        }
        if (master.rawQuery != null && variant.rawQuery == null) url += "?" + master.rawQuery
        if (master.rawUserInfo != null && variant.rawUserInfo == null) {
            url = url.replaceFirst("://", "://${master.rawUserInfo}@")
        }
        return url
    }
}
