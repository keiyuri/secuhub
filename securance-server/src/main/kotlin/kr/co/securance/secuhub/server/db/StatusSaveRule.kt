package kr.co.securance.secuhub.server.db

import kr.co.securance.secuhub.protocol.PacketDiffer
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/** 상태 패킷을 DB에 어떻게 반영할지. */
enum class StatusSaveAction {
    /** 쓰지 않는다. 달라진 값은 다음 갱신 때 함께 쓴다. */
    NONE,

    /** 당일 마지막 상태 행을 갱신한다. */
    UPDATE,

    /** 새 행으로 저장한다. */
    INSERT,
}

/**
 * 상태 데이터 저장 규칙(GateControl `StatusSaveTracker`와 같은 규칙).
 *
 * 통행 수·개폐·센서 감지는 사람이 지날 때마다 바뀌므로 "같은 데이터"로 보고 일정 간격으로 모아 쓰고,
 * 모드·장애·이벤트·연결 여부가 바뀌거나 날짜가 바뀌면 바로 새 행으로 저장한다. 판정 때문에 DB를 조회하지 않는다.
 */
object StatusSaveRule {
    const val MIN_INTERVAL_MINUTES = 3L
    const val MAX_INTERVAL_MINUTES = 10L
    const val DEFAULT_INTERVAL_MINUTES = 5L

    /** 정시 직전에는 밀린 통행을 먼저 쓴다. 다음 시간대나 다음 날 통계로 넘어가지 않게 한다. */
    private val HOUR_END_WINDOW: Duration = Duration.ofSeconds(60)

    private const val UNIT = SpeedGateProtocolConstants.STATUS_DATA_LENGTH
    private const val STATUS_START =
        SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
    private const val LOG_LENGTH = 36
    private const val ERROR_VALUE = 3 // 센서·통신·모터 바이트에서 이상을 뜻하는 값. 0~2는 감지 여부나 방향이다.

    data class Decision(
        val action: StatusSaveAction,
        /** 저장하지 않았지만 마지막 저장과 다른 값이 있는지(연결이 끊길 때 마저 쓴다). */
        val deferred: Boolean,
    )

    /** @param saved 마지막으로 저장한 패킷. 저장한 적이 없거나 저장에 실패했으면 null. */
    fun decide(
        saved: ByteArray?,
        savedDate: LocalDate?,
        savedAtMillis: Long,
        packet: ByteArray,
        now: LocalDateTime,
        nowMillis: Long,
        interval: Duration,
    ): Decision {
        if (saved == null || savedDate != now.toLocalDate()) return INSERT
        val changes = PacketDiffer.diff(saved, packet)
        val savedKey = keyOf(saved)
        val key = keyOf(packet)
        // 구조를 해석할 수 없으면 바뀐 원문을 그대로 남긴다.
        if (savedKey == null || key == null) return if (changes.anyChanged) INSERT else Decision(StatusSaveAction.NONE, false)
        if (!key.contentEquals(savedKey)) return INSERT

        val dirty = changes.laneChanges.any { it.anyChanged }
        val elapsed = nowMillis - savedAtMillis
        val hourEnding = now.plus(HOUR_END_WINDOW).hour != now.hour && elapsed >= HOUR_END_WINDOW.toMillis()
        // 시스템 시계가 뒤로 가면 간격을 잴 수 없으므로 바로 갱신한다.
        if (elapsed < 0 || elapsed >= interval.toMillis() || (dirty && hourEnding)) {
            return Decision(StatusSaveAction.UPDATE, false)
        }
        return Decision(StatusSaveAction.NONE, dirty)
    }

    /** 장치별 갱신 간격. 서버 재시작 뒤 모든 장치가 같은 순간에 갱신하지 않도록 IP로 최대 10%를 흩는다. */
    fun intervalFor(dtlIp: String, minutes: Long): Duration {
        val seconds = minutes * 60
        val jitter = Math.floorMod(dtlIp.hashCode().toLong(), seconds / 10 + 1)
        val spread = seconds + jitter
        return Duration.ofSeconds(if (spread <= MAX_INTERVAL_MINUTES * 60) spread else seconds - jitter)
    }

    /** "다른 데이터"인지 가르는 값만 모은다. 선언한 레인·로그 수가 실제 길이와 맞지 않으면 null. */
    private fun keyOf(packet: ByteArray): ByteArray? {
        if (packet.size < STATUS_START + SpeedGateProtocolConstants.TAIL_LENGTH) return null
        fun at(index: Int) = packet[index].toInt() and 0xFF
        // 레인 1대짜리 펌웨어는 레인 수를 0으로 보낸다. 그대로 읽으면 해석 불가로 처리되어 통행마다 새 행이 쌓인다.
        // 0이 아닌 값은 laneCountOf의 상한에 걸리지 않게 그대로 두어, 실제 길이와 맞지 않는 선언을 계속 걸러낸다.
        val lanes = at(STATUS_START - 1).let { if (it == 0) PacketDiffer.laneCountOf(packet) else it }
        val countOffset = SpeedGateProtocolConstants.HeaderOffset.DATA_COUNT
        val logs = (at(countOffset) shl 8) or at(countOffset + 1)
        val logEnd = STATUS_START + lanes * UNIT + logs * LOG_LENGTH
        val extra = packet.size - SpeedGateProtocolConstants.TAIL_LENGTH - logEnd
        if (lanes == 0 || extra < 0) return null

        // 선언 길이 밖의 구간은 뜻을 모르므로 바뀌면 원문을 남긴다.
        val key = ByteArray(lanes * UNIT + extra)
        for (lane in 0 until lanes) {
            val block = STATUS_START + lane * UNIT
            for (offset in 0 until UNIT) {
                if (isSignificant(offset, at(block + offset))) key[lane * UNIT + offset] = packet[block + offset]
            }
            // 미연결 레인은 거의 모든 값이 0이라 위 값만으로는 연결 변화를 놓칠 수 있다.
            // 비교에 쓰지 않는 마지막 칸에 연결 여부를 담는다.
            key[lane * UNIT + UNIT - 1] = if (PacketDiffer.isLaneConnected(packet, block)) 0 else 1
        }
        packet.copyInto(key, lanes * UNIT, logEnd, logEnd + extra)
        return key
    }

    /** 레인 블록(74바이트) 안의 위치별 의미. 나머지(인원·누계·출력·개폐·모터 부하)는 "같은 데이터"로 본다. */
    private fun isSignificant(offset: Int, value: Int): Boolean = when (offset) {
        in 0..4 -> true // 레인, 종류, 운영 모드, 보안 모드, 진출 시간 설정
        in 10..40 -> value >= ERROR_VALUE // 센서: 감지는 무시하고 이상만 본다
        41 -> true // 오류 코드
        in 58..61 -> true // 역방향 진입, 뒤따름, 장시간 대기, 되돌아 나옴
        in 63..65 -> true // 리모컨, 화재, AC 전원
        in 66..68 -> value >= ERROR_VALUE // 보조 보드 통신, 모터(1·2는 회전 방향)
        69, 72 -> true // 비상, AC 전원 실패
        else -> false
    }

    private val INSERT = Decision(StatusSaveAction.INSERT, false)
}
