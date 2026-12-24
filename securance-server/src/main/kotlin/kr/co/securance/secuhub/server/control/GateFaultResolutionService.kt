package kr.co.securance.secuhub.server.control

import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** 장애 해제 대상 분류. 리셋 명령 종류와 장비 자동 복구 신호 양쪽에서 쓴다. */
enum class GateFaultCategory {
    /** 게이트 전체(운영/안전 센서 + 서브보드 + 모터 + 전원). 시스템/메인보드 리셋에 대응. */
    ALL,

    /** 운영/안전 센서 계열. */
    SENSOR,

    /** 모터 계열. */
    MOTOR,

    /** 전원 장애(오브젝트 코드 `4E`). 리셋 명령 중에는 [ALL]만 함께 푼다. */
    POWER,
    ;

    companion object {
        /**
         * 리셋 명령 → 해제 대상 매핑.
         *
         * 레거시는 `tb_data_snd.snd_data_tp`를 `'_'`로 잘라 첫 토큰이 `RESET`이면 두 번째 토큰
         * (`MOTOR`/`OPER`/`GATE`)으로 분기했다(`ClsQuartzJobSendControl.FinalizeSuccessfulSend`).
         * 문자열 파싱은 오타 시 조용히 아무것도 해제하지 않으므로 열거형 매핑으로 대체한다.
         */
        fun of(command: SpeedGateControlCommand): GateFaultCategory? = when (command) {
            SpeedGateControlCommand.RESET_SYSTEM,
            SpeedGateControlCommand.RESET_BOARD,
            -> ALL

            SpeedGateControlCommand.RESET_OPERATION_SENSOR,
            SpeedGateControlCommand.RESET_SAFETY_SENSOR,
            -> SENSOR

            SpeedGateControlCommand.RESET_MOTOR -> MOTOR

            else -> null
        }
    }
}

/**
 * `tb_data_rcv_anal.resolve_yn` 갱신 — 장애/이벤트 해제 처리(2차 스프린트 3번 항목).
 *
 * 두 가지 경로에서 호출된다.
 * 1. **운영자 리셋**: 제어 명령이 실제로 장비로 나간 뒤 [resolveByResetCommand].
 *    레거시 `ClsQuartzJobSendControl.FinalizeSuccessfulSend`의 `UpdateResetFlag*` 호출에 대응하며,
 *    **전송이 확정된 경우에만** 호출해야 한다 — 전송되지 않은 명령으로 장애를 해제하면 실제로는
 *    고장 난 게이트가 화면에서 정상으로 보인다.
 * 2. **장비 자동 복구**: 상태 패킷에서 장애 비트가 사라지면 [resolveByRecovery].
 *    화재·비상이 있는 행은 제외한다 — 신호가 꺼져도 운영자가 리셋해야 풀린다([markFireEmergencyOff]).
 *    레거시 DB 트리거 `utrg_data_rcv_anlz`의 `ELSE` 분기(센서/화재/모터 복구 UPDATE)에 대응한다.
 *
 * ### 레거시 대비 변경점
 * 레거시는 해제 조건에 `dtl_ip`만 넣어, 다중 레인 장비에서 1번 레인을 리셋하면 **2번 레인의
 * 미해결 장애까지 함께 해제**되었다. 여기서는 `dtl_lane_no`를 조건에 포함해 리셋한 레인만 해제한다.
 */
@Service
class GateFaultResolutionService(
    private val analysisRepository: DataReceiveAnalysisRepository,
) {
    private val logger = LoggerFactory.getLogger(GateFaultResolutionService::class.java)

    /**
     * 리셋 명령에 따른 장애 해제. 리셋 계열이 아닌 명령이면 아무 것도 하지 않고 0을 반환한다.
     *
     * @return 해제된 분석 행 수.
     */
    @Transactional
    fun resolveByResetCommand(
        dtlIp: String,
        dtlLaneNo: Int,
        command: SpeedGateControlCommand,
        resolvedBy: String,
    ): Int {
        val category = GateFaultCategory.of(command)
        if (category == null) {
            logger.debug("리셋 계열이 아닌 명령이라 장애 해제를 건너뜁니다: {}", command)
            return 0
        }
        val now = LocalDateTime.now()
        val sinceYesterday = Duration.between(now.toLocalDate().minusDays(1).atStartOfDay(), now)
        val resolved = resolve(dtlIp, dtlLaneNo, category, resolvedBy, sinceYesterday)
        if (category != GateFaultCategory.ALL) return resolved

        // 화재·비상은 자동으로 해제되지 않으므로 며칠 지난 것도 여기서 풀 수 있어야 한다.
        val fromDate = now.minus(RECOVERY_LOOKBACK).format(ANAL_DATE_FORMAT)
        val confirmedBy = resolvedBy.ifBlank { "OPERATOR" }
        val ended = analysisRepository.resolveEndedFireEmergency(dtlIp, dtlLaneNo, fromDate, confirmedBy, now)
        // 신호가 아직 켜져 있으면 확인한 사람만 남기고, 신호가 꺼질 때 마감한다.
        val confirmed = analysisRepository.confirmFireEmergency(dtlIp, dtlLaneNo, fromDate, confirmedBy)
        if (ended > 0 || confirmed > 0) {
            logger.info(
                "게이트[{}] 레인 {} 화재·비상: 해제 {}건, 신호가 남아 확인만 {}건, 처리자={}",
                dtlIp, dtlLaneNo, ended, confirmed, confirmedBy,
            )
        }
        return resolved + ended
    }

    /**
     * 화재·비상 신호가 꺼졌음을 표시한다. 자동으로 해제하지는 않고 `resolve_date`에 종료 시각만 남긴다.
     * 운영자가 리셋으로 이미 확인한 행만 이때 마감한다.
     *
     * @param normal 장비가 오류 없음을 보냈는지. 다른 장애와 겹친 비상 행은 이때 종료로 본다.
     * @return 마감한 행 수.
     */
    @Transactional
    fun markFireEmergencyOff(dtlIp: String, dtlLaneNo: Int, fireOff: Boolean, emergencyOff: Boolean, normal: Boolean): Int {
        val now = LocalDateTime.now()
        val fromDate = now.minus(RECOVERY_LOOKBACK).format(ANAL_DATE_FORMAT)
        val closed = analysisRepository.closeConfirmedFireEmergency(dtlIp, dtlLaneNo, fromDate, fireOff, emergencyOff, now)
        analysisRepository.markFireEmergencyEnded(dtlIp, dtlLaneNo, fromDate, fireOff, emergencyOff, normal, now)
        return closed
    }

    /**
     * 장비가 장애 비트를 내렸을 때의 자동 해제.
     *
     * 대시보드는 7일 전 0시부터 보여 주므로 그보다 긴 [RECOVERY_LOOKBACK]을 본다. 짧으면 이미 끝난 장애가
     * 화면에 남는다. 장애 행의 `anal_date`는 최초 발생 시각이다.
     */
    @Transactional
    fun resolveByRecovery(dtlIp: String, dtlLaneNo: Int, category: GateFaultCategory): Int =
        resolve(dtlIp, dtlLaneNo, category, RECOVERY_USER, RECOVERY_LOOKBACK)

    private fun resolve(
        dtlIp: String,
        dtlLaneNo: Int,
        category: GateFaultCategory,
        resolvedBy: String,
        lookback: Duration,
    ): Int {
        val now = LocalDateTime.now()
        val automatic = resolvedBy == RECOVERY_USER
        val fromDate = now.minus(lookback).format(ANAL_DATE_FORMAT)
        val toDate = now.format(ANAL_DATE_FORMAT)

        val resolved = when (category) {
            GateFaultCategory.ALL ->
                analysisRepository.resolveAllErrors(dtlIp, dtlLaneNo, fromDate, toDate, resolvedBy, now)

            GateFaultCategory.SENSOR ->
                analysisRepository.resolveSensorErrors(dtlIp, dtlLaneNo, fromDate, toDate, resolvedBy, now, automatic)

            GateFaultCategory.MOTOR ->
                analysisRepository.resolveMotorErrors(dtlIp, dtlLaneNo, fromDate, toDate, resolvedBy, now, automatic)

            GateFaultCategory.POWER ->
                analysisRepository.resolvePowerErrors(dtlIp, dtlLaneNo, fromDate, toDate, resolvedBy, now, automatic)
        }

        if (resolved > 0) {
            logger.info(
                "게이트[{}] 레인 {} 장애 해제: 분류={}, {}건, 처리자={}",
                dtlIp, dtlLaneNo, category, resolved, resolvedBy,
            )
        }
        return resolved
    }

    companion object {
        /** `anal_date` 컬럼 포맷(`yyyyMMddHHmm`) — 문자열 비교로 범위를 거르므로 자릿수가 고정이어야 한다. */
        private val ANAL_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmm")

        private val RECOVERY_LOOKBACK: Duration = Duration.ofDays(8)

        /** 장비 자동 복구로 해제된 행의 `resolve_user` 값(레거시 트리거와 동일). */
        const val RECOVERY_USER = "SYSTEM"
    }
}
