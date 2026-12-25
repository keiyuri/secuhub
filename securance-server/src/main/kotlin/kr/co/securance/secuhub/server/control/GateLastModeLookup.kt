package kr.co.securance.secuhub.server.control

import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import kr.co.securance.secuhub.protocol.GateLastMode
import kr.co.securance.secuhub.protocol.GateStatusAnalyzer
import kr.co.securance.secuhub.protocol.PacketDiffer
import kr.co.securance.secuhub.protocol.SpeedGateControlPayload
import kr.co.securance.secuhub.server.config.ServerModeConfig
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 리셋·예약 해제 패킷에 실을 마지막 보고 모드를 찾는다. 이 인스턴스에 연결된 장비면 마지막 상태 패킷을,
 * 아니면(미접속·다른 인스턴스에 접속) `tb_opr_status`의 최신 행을 본다.
 */
@Component
class GateLastModeLookup(
    private val registry: GateConnectionRegistryImpl,
    private val oprStatusRepository: OprStatusRepository,
    private val config: ServerModeConfig,
) {
    private val logger = LoggerFactory.getLogger(GateLastModeLookup::class.java)

    /** @property live 이 인스턴스에 연결된 장비가 방금 보고한 값이면 true, 저장된 값이거나 모르면 false. */
    data class Reading(val mode: GateLastMode?, val live: Boolean)

    /** 모드와 그 출처. 모드 유지는 보조 기능이라, 조회에 실패해도 명령 자체는 보낼 수 있어야 한다. */
    fun read(dtlIp: String, dtlLaneNo: Int): Reading {
        fromConnection(dtlIp, dtlLaneNo)?.let { return Reading(it, live = true) }
        val stored = try {
            fromDatabase(dtlIp, dtlLaneNo)
        } catch (ex: Exception) {
            logger.warn("게이트[{}] 레인 {} 마지막 모드 조회 실패", dtlIp, dtlLaneNo, ex)
            null
        }
        return Reading(stored, live = false)
    }

    /** 명령에 실을 모드. 알 수 없으면 null이다. */
    fun find(dtlIp: String, dtlLaneNo: Int): GateLastMode? {
        val mode = read(dtlIp, dtlLaneNo).mode
        if (mode?.hasUserMode != true) {
            logger.warn("게이트[{}] 레인 {}의 마지막 모드를 알 수 없어 명령을 Normal 모드로 보냅니다.", dtlIp, dtlLaneNo)
        }
        return mode
    }

    /** 리셋이면 마지막 모드와 설정한 리셋 배치를 붙인 페이로드. 다른 명령은 조회하지 않는다. */
    fun payloadOf(request: GateControlRequest): SpeedGateControlPayload =
        if (request.command.isReset) {
            if (request.command.isAcFallback(config.resetLayout)) {
                logger.warn(
                    "게이트[{}] 레인 {} {} 리셋은 SPEC 배치에 칸이 없어 AC 전원 리셋으로 보냅니다.",
                    request.dtlIp, request.dtlLaneNo, request.command.legacyCode,
                )
            }
            request.payload.copy(
                lastMode = find(request.dtlIp, request.dtlLaneNo),
                resetLayout = config.resetLayout,
            )
        } else {
            request.payload
        }

    private fun fromConnection(dtlIp: String, dtlLaneNo: Int): GateLastMode? {
        val packet = registry.findConnection(dtlIp)?.lastStatusPacket ?: return null
        val offset = PacketDiffer.laneOffsetsOf(packet)[dtlLaneNo] ?: return null
        // 센서가 분리된 레인의 0 블록에는 모드가 없다.
        if (!PacketDiffer.isLaneConnected(packet, offset)) return null
        return GateStatusAnalyzer.analyzeLane(packet, offset)?.let { GateLastMode(it.userMode, it.securityMode) }
    }

    private fun fromDatabase(dtlIp: String, dtlLaneNo: Int): GateLastMode? {
        val row = oprStatusRepository
            .findFirstByIdDtlIpAndIdDtlLaneNoAndUseYnOrderByIdOprDateDescIdOprSeqDesc(dtlIp, dtlLaneNo, "Y") ?: return null
        val userMode = row.userMode?.trim()?.toIntOrNull() ?: return null
        return GateLastMode(userMode, row.securityMode?.trim()?.toIntOrNull() ?: 0)
    }
}
