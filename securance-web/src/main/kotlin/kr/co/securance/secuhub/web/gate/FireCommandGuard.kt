package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.common.util.IpMaskingUtil
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 화재·비상이 해제되지 않은 레인에 폐쇄·모드 변경을 보내면 대피 중 게이트가 닫힐 수 있어, 보내기 전에
 * 확인을 받는다(GateControl `SR_C_FireCommandGuard`와 같은 규칙). 개방(OP·RP)은 대피를 돕는
 * 방향이라 묻지 않는다.
 */
@Component
class FireCommandGuard(
    private val analysisRepository: DataReceiveAnalysisRepository,
    // 이 기간 안의 해제 전 화재·비상이 있는 레인만 다시 묻는다. 범위 밖 값은 1~30일로 맞춘다.
    @Value("\${securance.alarm.reconfirm-days:3}") private val reconfirmDays: Long = 3,
) {
    private val logger = LoggerFactory.getLogger(FireCommandGuard::class.java)

    /** @return 확인을 받아야 하면 경고 문구, 아니면 null. */
    fun warning(commandCode: String, targets: Collection<Pair<String, Int>>): String? {
        val code = commandCode.trim().uppercase()
        if (code.startsWith("OP") || code.startsWith("RP")) return null

        val burning = try {
            val from = LocalDateTime.now().minusDays(reconfirmDays.coerceIn(1, 30)).format(ANAL_DATE_FORMAT)
            analysisRepository.findBurningLanes(from)
                .mapTo(HashSet()) { (it[0] as String).trim() to (it[1] as Number).toInt() }
        } catch (ex: Exception) {
            // 확인하지 못한 것을 "화재·비상 없음"으로 보지 않는다.
            logger.error("화재·비상 상태 조회 실패", ex)
            return "화재·비상 상태를 확인하지 못했습니다. 확인한 뒤 다시 보내세요."
        }

        val hit = targets.filter { (ip, lane) -> ip.trim() to lane in burning }
        if (hit.isEmpty()) return null
        val lanes = hit.take(MAX_LISTED).joinToString { (ip, lane) -> "${IpMaskingUtil.display(ip)} (Lane $lane)" }
        val more = if (hit.size > MAX_LISTED) " 외" else ""
        return "화재·비상이 해제되지 않은 레인 ${hit.size}개가 대상에 있습니다: $lanes$more. 게이트가 닫히거나 동작이 바뀔 수 있습니다."
    }

    private companion object {
        const val MAX_LISTED = 10
        val ANAL_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmm")
    }
}
