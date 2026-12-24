package kr.co.securance.secuhub.server.tcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.time.Duration

/**
 * 등록된 게이트 IP의 메모리 목록. 미등록 IP가 접속을 반복해도 DB는 [refreshInterval]에 한 번만 조회한다.
 *
 * 새로 등록한 게이트는 최대 [refreshInterval] 뒤의 재접속부터 받아들인다. 목록에 남아 있는 IP는 호출자가
 * DB로 다시 확인하므로, 삭제된 게이트가 목록 때문에 받아들여지지는 않는다.
 */
internal class RegisteredGateIps(
    private val refreshInterval: Duration = Duration.ofSeconds(10),
    private val nanoTime: () -> Long = System::nanoTime,
    private val load: () -> List<String>,
) {
    private class Snapshot(val ips: Set<String>, val loadedAt: Long)

    private val logger = LoggerFactory.getLogger(RegisteredGateIps::class.java)
    private val refreshLock = Mutex()

    @Volatile
    private var snapshot: Snapshot? = null

    suspend fun contains(ip: String): Boolean {
        val current = snapshot
        if (current != null && (ip in current.ips || isFresh(current))) return ip in current.ips
        // 갱신은 한 요청만 한다. DB가 멈췄을 때 모두 기다리게 하면 미등록 접속이 쌓여 연결 상한을 채운다.
        if (current != null && refreshLock.isLocked) return false
        return refreshLock.withLock {
            // 기다리는 동안 다른 접속이 이미 갱신했으면 그 결과를 쓴다.
            val latest = snapshot
            if (latest != null && isFresh(latest)) latest else refresh(latest)
        }.ips.contains(ip)
    }

    private fun isFresh(target: Snapshot) = nanoTime() - target.loadedAt < refreshInterval.toNanos()

    private suspend fun refresh(previous: Snapshot?): Snapshot {
        val ips = try {
            withContext(Dispatchers.IO) { load() }.mapTo(HashSet()) { it.trim() }
        } catch (ex: Exception) {
            if (ex is kotlinx.coroutines.CancellationException) throw ex
            // DB 장애 중에 접속마다 다시 조회하면 장애를 키운다. 이전 목록으로 다음 갱신까지 버틴다.
            logger.error("등록된 게이트 IP를 읽지 못했습니다. 이전 목록을 계속 씁니다.", ex)
            previous?.ips.orEmpty()
        }
        return Snapshot(ips, nanoTime()).also { snapshot = it }
    }
}
