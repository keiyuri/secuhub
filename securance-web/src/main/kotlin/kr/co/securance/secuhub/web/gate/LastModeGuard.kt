package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.protocol.GateLastMode
import kr.co.securance.secuhub.server.control.GateLastModeLookup
import kr.co.securance.secuhub.common.util.IpMaskingUtil
import kr.co.securance.secuhub.web.common.GateKey
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 리셋·예약 해제는 게이트의 마지막 모드를 함께 보낸다. 그 모드를 모르거나 현재 상태와 다를 수 있으면 닫아 둔
 * 게이트가 카드 통행으로 바뀔 수 있어, 보내기 전에 확인을 받는다(GateControl `ResetModeWarning`·`ReleaseModeWarning`과 같은 취지).
 */
@Component
class LastModeGuard(
    private val lastModeLookup: GateLastModeLookup,
    private val dataSendRepository: DataSendRepository,
) {
    private val logger = LoggerFactory.getLogger(LastModeGuard::class.java)

    /** @property laneKeys 확인이 필요한 레인. 화면이 그대로 돌려보내면 그 레인만 확인된 것으로 본다. */
    data class Warning(val message: String, val laneKeys: List<String>)

    /**
     * @param confirmed 이미 확인받은 레인의 [Warning.laneKeys]. 확인한 뒤 대상을 바꾸면 새로 들어온 레인은 다시 묻는다.
     * @return 확인을 받아야 하면 경고, 아니면 null.
     */
    fun warning(targets: Collection<Pair<String, Int>>, confirmed: Collection<String> = emptyList()): Warning? {
        if (targets.isEmpty()) return null
        val changing = recentlyChanged()
        val unknown = mutableListOf<Pair<String, Int>>()
        val stored = mutableListOf<Pair<String, Int>>()
        val pending = mutableListOf<Pair<String, Int>>()
        for (lane in targets.map { (ip, no) -> ip.trim() to no }.distinct()) {
            val reading = lastModeLookup.read(lane.first, lane.second)
            when {
                reading.mode?.hasUserMode != true -> unknown += lane
                !reading.live -> stored += lane
                changing == null || lane in changing -> pending += lane
            }
        }

        val doubtful = unknown + stored + pending
        val keys = doubtful.map { (ip, no) -> "${GateKey.of(ip)}/$no" }
        if (confirmed.containsAll(keys)) return null

        val message = buildString {
            append("리셋과 예약 해제는 게이트의 마지막 모드를 함께 보냅니다. 다음 레인은 그 모드가 현재 상태와 다를 수 있습니다.")
            appendLanes("마지막 모드를 알 수 없음(입 카드/출 카드로 보내므로, 닫힘 게이트라면 카드 통행이 가능해질 수 있습니다)", unknown)
            appendLanes("연결되어 있지 않거나 아직 상태를 보고하지 않아 저장된 모드로 보냄", stored)
            appendLanes(if (changing == null) "최근에 모드를 바꿨는지 확인하지 못함" else "1분 안에 모드 변경 명령을 보냄", pending)
        }
        return Warning(message, keys)
    }

    /**
     * 모드 변경·예약 적용에서 고르지 않은 칸을 마지막 모드로 채울 때의 확인.
     * 확인 키에 실제로 보낼 모드를 넣어, 확인한 뒤 고른 모드나 장비의 모드가 바뀌면 다시 묻는다.
     *
     * @param modeCode 운영·보안 모드 코드 네 글자. 고르지 않은 칸은 [GateLastMode.KEEP]이다.
     */
    fun keepWarning(
        modeCode: String,
        targets: Collection<Pair<String, Int>>,
        confirmed: Collection<String> = emptyList(),
    ): Warning? {
        val keepUser = modeCode.startsWith(GateLastMode.KEEP)
        val keepSecurity = modeCode.endsWith(GateLastMode.KEEP)
        if (targets.isEmpty() || (!keepUser && !keepSecurity)) return null

        val changing = recentlyChanged()
        val keys = linkedSetOf<String>()
        val unknownUser = mutableListOf<Pair<String, Int>>()
        val unknownSecurity = mutableListOf<Pair<String, Int>>()
        val passable = mutableListOf<Pair<String, Int>>()
        val stored = mutableListOf<Pair<String, Int>>()
        val pending = mutableListOf<Pair<String, Int>>()
        for (lane in targets.map { (ip, no) -> ip.trim() to no }.distinct()) {
            val (mode, live) = lastModeLookup.read(lane.first, lane.second)
            val lists = buildList {
                if (keepUser && mode?.userCode == null) add(unknownUser)
                if (keepUser && mode?.userCode != null && mode.isPassable) add(passable)
                if (keepSecurity && mode?.securityCode == null) add(unknownSecurity)
                if (mode != null && !live) add(stored)
                if (mode != null && live && (changing == null || lane in changing)) add(pending)
            }
            if (lists.isEmpty()) continue
            lists.forEach { it += lane }
            keys += "${GateKey.of(lane.first)}/${lane.second}/${GateLastMode.fill(modeCode, mode)}"
        }
        if (confirmed.containsAll(keys)) return null

        val message = buildString {
            append("고르지 않은 모드는 게이트의 마지막 모드로 보냅니다. 다음 레인을 확인하세요. 다른 모드로 보내려면 직접 고르세요.")
            appendLanes("현재 운영 모드를 알 수 없음(입 카드/출 카드로 보내므로, 닫힘 게이트라면 카드 통행이 가능해질 수 있습니다)", unknownUser)
            appendLanes("카드 없이 지날 수 있는 모드를 그대로 유지함", passable)
            appendLanes("현재 보안 모드를 알 수 없음(지정하지 않고 보냄)", unknownSecurity)
            appendLanes("연결되어 있지 않거나 아직 상태를 보고하지 않아 저장된 모드로 보냄", stored)
            appendLanes(if (changing == null) "최근에 모드를 바꿨는지 확인하지 못함" else "1분 안에 모드 변경 명령을 보냄", pending)
        }
        return Warning(message, keys.toList())
    }

    private fun StringBuilder.appendLanes(reason: String, lanes: List<Pair<String, Int>>) {
        if (lanes.isEmpty()) return
        append("\n- ").append(reason).append(": ").append(lanes.size).append("개 — ")
        append(lanes.take(MAX_LISTED).joinToString { (ip, no) -> "${IpMaskingUtil.display(ip)} (Lane $no)" })
        if (lanes.size > MAX_LISTED) append(" 외")
    }

    /** 모드 변경 직후에는 장비의 새 상태가 아직 보고되지 않았을 수 있다. 조회에 실패하면 null이다. */
    private fun recentlyChanged(): Set<Pair<String, Int>>? = try {
        val from = LocalDateTime.now().minusSeconds(CHANGE_SETTLE_SECONDS).format(SND_DATE_FORMAT)
        dataSendRepository.findLanesWithModeChangeSince(from)
            .mapTo(HashSet()) { (it[0] as String).trim() to (it[1] as Number).toInt() }
    } catch (ex: Exception) {
        // 확인하지 못한 것을 "변경 없음"으로 보지 않는다.
        logger.error("최근 모드 변경 명령 조회 실패", ex)
        null
    }

    private companion object {
        const val MAX_LISTED = 10
        const val CHANGE_SETTLE_SECONDS = 60L
        val SND_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    }
}
