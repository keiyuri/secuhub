package kr.co.securance.secuhub.web.common

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 브라우저가 제어 대상을 가리킬 때 IP 대신 쓰는 임의의 키.
 *
 * 같은 IP는 항상 같은 키를 받는다. 화면이 같은 장비로 가는 명령을 차례로 보내는 데 쓰기 때문이다.
 * 메모리에만 두므로 서버를 다시 시작하면 바뀌고, 그 전에 열어 둔 화면은 새로고침해야 한다.
 * 접근 권한은 키가 아니라 요청마다 레인 범위로 검사한다.
 */
object GateKey {
    private val keyByIp = ConcurrentHashMap<String, String>()
    private val ipByKey = ConcurrentHashMap<String, String>()

    fun of(ip: String): String = keyByIp.computeIfAbsent(ip.trim()) { value ->
        UUID.randomUUID().toString().also { ipByKey[it] = value }
    }

    /** 발급한 적 없는 키면 null. */
    fun ipOf(key: String): String? = ipByKey[key]
}
