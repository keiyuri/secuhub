package kr.co.securance.secuhub.server.tcp

import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.protocol.LogEventCodec
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.io.File
import java.io.RandomAccessFile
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
        pending.appendLines(listOf("${logs.dtlIp}\t${logs.entryCount}\t${HexCodec.toHex(logs.data)}"))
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
                File(directory, "rejected.tsv").appendLines(listOf(line))
            } else if (!save(logs)) {
                break
            }
            done++
        }
        synchronized(this) {
            val rest = lines.drop(done)
            if (rest.isNotEmpty()) pending.appendLines(rest)
            Files.delete(replaying.toPath())
        }
        return done
    }

    /**
     * 앞선 쓰기가 디스크 부족이나 강제 종료로 줄 중간에서 끊겼으면 줄을 먼저 나눈다.
     * 그대로 붙이면 온전한 새 줄까지 읽을 수 없게 된다.
     */
    private fun File.appendLines(lines: List<String>) {
        val torn = length() > 0 && RandomAccessFile(this, "r").use {
            it.seek(it.length() - 1)
            it.read() != '\n'.code
        }
        appendText(lines.joinToString("", prefix = if (torn) "\n" else "") { "$it\n" })
    }

    private fun parse(line: String): SpooledGateLogs? {
        val parts = line.split('\t')
        if (parts.size != 3) return null
        val count = parts[1].toIntOrNull() ?: return null
        val data = runCatching { HexCodec.fromHex(parts[2]) }.getOrNull() ?: return null
        // 쓰다가 끊긴 줄도 16진수로는 올바를 수 있다. 일부 엔트리만 저장하고 끝내지 않도록 길이까지 맞아야 받는다.
        if (count <= 0 || data.size != count * LogEventCodec.ENTRY_LENGTH) return null
        return SpooledGateLogs(parts[0], count, data)
    }
}
