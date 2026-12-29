package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.security.AccessScopeProvider
import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import kr.co.securance.secuhub.protocol.SpeedGateSecurityMode
import kr.co.securance.secuhub.server.control.GateControlRequest
import kr.co.securance.secuhub.server.control.GateControlResult
import kr.co.securance.secuhub.server.control.GateControlService as ServerGateControlService
import kr.co.securance.secuhub.server.control.GateFaultResolutionService
import kr.co.securance.secuhub.web.common.GateKey
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 제어 명령 처리 결과 응답 본문.
 *
 * @param resolvedFaults 이 요청으로 해제된 `tb_data_rcv_anal` 장애 건수(리셋 명령에서만 0 초과).
 */
data class GateControlResponse(
    val result: GateControlResult,
    val message: String,
    val resolvedFaults: Int = 0,
    /** true면 화면이 사용자 확인을 받은 뒤 `confirmFire=true`로 다시 요청한다. */
    val fireConfirmRequired: Boolean = false,
    /** true면 화면이 사용자 확인을 받은 뒤 `confirmMode=true`로 다시 요청한다. */
    val modeConfirmRequired: Boolean = false,
)

/**
 * 게이트 제어/리셋 엔드포인트(계획서 5.5절).
 *
 * 레거시 `SR_F_GateControl`(개방/폐쇄/모드 변경)과 `SR_F_GateReset`(시스템/센서/모터 리셋)의
 * 버튼 핸들러에 대응한다. 접근 권한은 별도 애너테이션 없이
 * [kr.co.securance.secuhub.web.security.SecurityConfig]의 URL 규칙
 * (`/api/gate-control` 하위 전체 → ROLE_CONTROL 또는 ROLE_ADMIN)으로 통제한다.
 */
@RestController
@RequestMapping("/api/gate-control")
class GateControlApiController(
    private val gateControlService: ServerGateControlService,
    private val faultResolutionService: GateFaultResolutionService,
    private val fireGuard: FireCommandGuard,
    private val lastModeGuard: LastModeGuard,
    private val scopeProvider: AccessScopeProvider,
) {
    private val logger = LoggerFactory.getLogger(GateControlApiController::class.java)

    /** 운영 모드/도어 개폐 등 일반 제어 명령. */
    @PostMapping("/command")
    fun command(
        @RequestParam gateKey: String,
        @RequestParam dtlLaneNo: Int,
        @RequestParam command: SpeedGateControlCommand,
        @RequestParam(required = false) securityMode: SpeedGateSecurityMode?,
        @AuthenticationPrincipal user: UserDetails?,
        @RequestParam(defaultValue = "false") confirmFire: Boolean = false,
    ): ResponseEntity<GateControlResponse> {
        // 리셋은 마지막 모드를 함께 보내므로, 그 모드를 확인하고 장애 해제까지 하는 reset 경로로만 받는다.
        if (command.isReset) {
            return ResponseEntity.badRequest().body(
                GateControlResponse(GateControlResult.REJECTED, "리셋 명령은 리셋 요청으로 보내야 합니다: $command"),
            )
        }
        val dtlIp = GateKey.ipOf(gateKey) ?: return unknownGate()
        // 범위 밖 레인의 화재 여부가 경고 문구로 새지 않도록 범위를 먼저 본다.
        outOfScope(dtlIp, dtlLaneNo)?.let { return it }
        val warning = if (confirmFire) null else fireGuard.warning(command.legacyCode, listOf(dtlIp to dtlLaneNo))
        if (warning != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(GateControlResponse(GateControlResult.REJECTED, warning, fireConfirmRequired = true))
        }
        return dispatch(dtlIp, dtlLaneNo, command, securityMode, user)
    }

    /**
     * 리셋/장애 해제 명령 — 레거시 `SR_F_GateReset` + `UpdateResetFlag*` 계열.
     *
     * ### 장애 해제(`tb_data_rcv_anal.resolve_yn`) 시점
     * - **QUEUED 모드**: 여기서 해제하지 않는다. 명령이 접수만 된 상태이므로,
     *   [kr.co.securance.secuhub.server.control.GateControlDispatcher]가 **장비 ACK를 확인한 뒤**
     *   해제한다. 레거시는 전송 직후 해제해, 장비가 명령을 받지 못했어도 화면에서는 장애가
     *   사라지는 문제가 있었다.
     * - **DIRECT 모드**: 액터 체인에 전송이 등록된 시점(SENT)에 해제한다. DIRECT에는 ACK 추적이
     *   없으므로 이것이 가능한 가장 늦은 시점이다.
     */
    @PostMapping("/reset")
    fun reset(
        @RequestParam gateKey: String,
        @RequestParam dtlLaneNo: Int,
        @RequestParam command: SpeedGateControlCommand,
        @AuthenticationPrincipal user: UserDetails?,
        @RequestParam(defaultValue = "false") confirmMode: Boolean = false,
    ): ResponseEntity<GateControlResponse> {
        if (!command.isReset) {
            return ResponseEntity.badRequest().body(
                GateControlResponse(GateControlResult.REJECTED, "리셋 명령이 아닙니다: $command"),
            )
        }

        val dtlIp = GateKey.ipOf(gateKey) ?: return unknownGate()
        // 범위 밖 레인의 연결·모드 상태가 경고 문구로 새지 않도록 범위를 먼저 본다.
        outOfScope(dtlIp, dtlLaneNo)?.let { return it }
        val warning = if (confirmMode) null else lastModeGuard.warning(listOf(dtlIp to dtlLaneNo))
        if (warning != null) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(GateControlResponse(GateControlResult.REJECTED, warning.message, modeConfirmRequired = true))
        }

        val response = dispatch(dtlIp, dtlLaneNo, command, securityMode = null, user = user)
        if (response.body?.result != GateControlResult.SENT) return response

        val resolved = try {
            faultResolutionService.resolveByResetCommand(
                dtlIp = dtlIp,
                dtlLaneNo = dtlLaneNo,
                command = command,
                resolvedBy = user?.username ?: "SYSTEM",
            )
        } catch (ex: Exception) {
            // 명령은 이미 장비로 나갔다 — 해제 실패로 요청 전체를 실패 처리하면 운영자가 같은
            // 리셋을 반복해 게이트를 여러 번 리셋하게 된다. 실패는 로그로만 남긴다.
            logger.error("게이트[{}] 레인 {} 리셋 후 장애 해제 실패", dtlIp, dtlLaneNo, ex)
            0
        }

        return ResponseEntity.ok(
            GateControlResponse(
                GateControlResult.SENT,
                "리셋 명령을 게이트로 전송했습니다. 장애 ${resolved}건을 해제했습니다.",
                resolved,
            ),
        )
    }

    /** 화재·비상 해제. 장비에 명령을 보내지 않고, 신호가 꺼진 경보 기록만 해결한다. */
    @PostMapping("/alarm-clear")
    fun clearAlarm(
        @RequestParam gateKey: String,
        @RequestParam dtlLaneNo: Int,
        @AuthenticationPrincipal user: UserDetails?,
    ): ResponseEntity<GateControlResponse> {
        val dtlIp = GateKey.ipOf(gateKey) ?: return unknownGate()
        outOfScope(dtlIp, dtlLaneNo)?.let { return it }
        val cleared = faultResolutionService.clearFireEmergency(dtlIp, dtlLaneNo, user?.username ?: "SYSTEM")
        if (cleared == 0) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(
                GateControlResponse(GateControlResult.REJECTED, "해제하지 않았습니다. 신호가 아직 켜져 있거나 해제할 화재·비상이 없습니다."),
            )
        }
        val remaining = faultResolutionService.countOpenFireEmergency(dtlIp, dtlLaneNo)
        val left = if (remaining > 0) " 켜져 있거나 확인하지 않은 ${remaining}건은 남아 있습니다." else ""
        return ResponseEntity.ok(GateControlResponse(GateControlResult.SENT, "화재·비상 ${cleared}건을 해제했습니다.$left", cleared))
    }

    /** 서버를 다시 시작하기 전에 연 화면이거나 만들어 낸 키다. */
    private fun unknownGate(): ResponseEntity<GateControlResponse> = ResponseEntity.badRequest()
        .body(GateControlResponse(GateControlResult.REJECTED, "게이트를 확인할 수 없습니다. 화면을 새로고침한 뒤 다시 시도하세요."))

    private fun outOfScope(dtlIp: String, dtlLaneNo: Int): ResponseEntity<GateControlResponse>? {
        val lanes = scopeProvider.allowedLanes() ?: return null
        if (dtlIp to dtlLaneNo in lanes) return null
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
            .body(GateControlResponse(GateControlResult.REJECTED, "권한 범위를 벗어난 게이트입니다."))
    }

    private fun dispatch(
        dtlIp: String,
        dtlLaneNo: Int,
        command: SpeedGateControlCommand,
        securityMode: SpeedGateSecurityMode?,
        user: UserDetails?,
    ): ResponseEntity<GateControlResponse> {
        // 화면의 트리가 걸러져 있어도 API는 임의의 레인을 받으므로 여기서 다시 확인한다.
        outOfScope(dtlIp, dtlLaneNo)?.let { return it }
        val result = gateControlService.send(
            GateControlRequest(
                dtlIp = dtlIp,
                dtlLaneNo = dtlLaneNo,
                command = command,
                securityMode = securityMode,
                requestedBy = user?.username,
            ),
        )
        logger.info(
            "제어 명령 요청: ip={}, lane={}, cmd={}, 보안등급={}, 사용자={}, 결과={}",
            dtlIp, dtlLaneNo, command, securityMode, user?.username, result,
        )

        return when (result) {
            GateControlResult.SENT ->
                ResponseEntity.ok(GateControlResponse(result, "명령을 게이트로 전송했습니다."))

            GateControlResult.QUEUED ->
                ResponseEntity.accepted()
                    .body(GateControlResponse(result, "명령을 접수했습니다. 곧 게이트로 전송됩니다."))

            GateControlResult.NOT_CONNECTED ->
                ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(GateControlResponse(result, "게이트가 접속되어 있지 않습니다."))

            GateControlResult.REJECTED ->
                ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(GateControlResponse(result, "게이트 처리 대기열이 가득 차 명령이 거부되었습니다."))
        }
    }
}
