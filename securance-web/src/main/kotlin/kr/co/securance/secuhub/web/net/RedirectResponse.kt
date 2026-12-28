package kr.co.securance.secuhub.web.net

/** 요청 머리(요청 줄·헤더)만 보고 다른 방식의 같은 주소로 넘기는 응답을 만든다. */
internal object RedirectResponse {
    const val MAX_HEAD_BYTES = 8192

    // 클라이언트가 보낸 값을 Location에 그대로 싣기 때문에, 주소에 쓰는 글자만 받는다.
    private val HOST = Regex("""^(\[[0-9A-Fa-f:.]+]|[A-Za-z0-9._-]+)(:\d{1,5})?$""")
    private val TARGET = Regex("""^/[\x21-\x7e]*$""")

    fun isComplete(head: String): Boolean = "\r\n\r\n" in head

    fun of(head: String, scheme: String): ByteArray {
        val lines = head.substringBefore("\r\n\r\n").split("\r\n")
        val target = lines.first().split(' ').getOrNull(1)
        val host = lines.drop(1)
            .firstOrNull { it.startsWith("host:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        val status = if (target != null && host != null && TARGET.matches(target) && HOST.matches(host)) {
            // 301은 브라우저가 기억해서, 방식을 되돌렸을 때 무한 반복이 된다.
            "307 Temporary Redirect\r\nLocation: $scheme://$host$target\r\nCache-Control: no-store"
        } else {
            "400 Bad Request"
        }
        return "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
    }
}
