package kr.co.securance.secuhub.server.tcp

import kr.co.securance.secuhub.common.util.HexCodec
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 보존 파일 한 줄 — 게이트 1대의 로그 엔트리 원본 묶음. */
data class SpooledGateLogs(val dtlIp: String, val entryCount: Int, val data: ByteArray)

/**
 * DB에 저장하지 못한 게이트 로그의 파일 보존소.
 *
 * 패킷 ACK는 DB 저장 전에 나가고 장비는 ACK받은 로그를 다시 보내지 않으므로, 저장 실패·큐 포화·종료
 * 시점에 원본을 남기지 않으면 출입 기록이 사라진다(GateControl `OverflowSpool`과 같은 목적).
 */
@Component
class GateLogSpool(
    @Value("\${securance.gate-log.spool-dir:./data/gate-log-spool}") spoolDir: String,
) {
    private val directory = File(spoolDir)
    private val pending = File(directory, "pending.tsv")
    private val replaying = File(directory, "replaying.tsv")

    @Synchronized
    fun append(logs: SpooledGateLogs) {
        Files.createDirectories(directory.toPath())
        pending.appendText("${logs.dtlIp}\t${logs.entryCount}\t${HexCodec.toHex(logs.data)}\n")
    }

    /**
     * 보존분을 [save]로 다시 저장한다. [save]가 false를 돌려주면 그 줄부터 남겨 두고 멈춘다.
     * 도중에 프로세스가 죽으면 다음 호출이 처음부터 다시 하므로, [save]는 중복 저장에 안전해야 한다.
     *
     * @return 다시 저장한 줄 수.
     */
    fun replay(save: (SpooledGateLogs) -> Boolean): Int {
        synchronized(this) {
            if (!replaying.exists()) {
                if (!pending.exists()) return 0
                Files.move(pending.toPath(), replaying.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
        }
        val lines = replaying.readLines().filter { it.isNotBlank() }
        var done = 0
        for (line in lines) {
            val logs = parse(line)
            if (logs == null) {
                File(directory, "rejected.tsv").appendText("$line\n")
            } else if (!save(logs)) {
                break
            }
            done++
        }
        synchronized(this) {
            val rest = lines.drop(done)
            if (rest.isNotEmpty()) pending.appendText(rest.joinToString("") { "$it\n" })
            Files.delete(replaying.toPath())
        }
        return done
    }

    private fun parse(line: String): SpooledGateLogs? {
        val parts = line.split('\t')
        if (parts.size != 3) return null
        val count = parts[1].toIntOrNull() ?: return null
        val data = runCatching { HexCodec.fromHex(parts[2]) }.getOrNull() ?: return null
        return SpooledGateLogs(parts[0], count, data)
    }
}
