package kr.co.securance.secuhub.server.tcp

import kr.co.securance.secuhub.protocol.GatePacket
import kr.co.securance.secuhub.protocol.PacketDiffer
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import kr.co.securance.secuhub.server.connection.GateConnectionState
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 1차 스캐폴드 기본 패킷 핸들러.
 *
 * `GATE_STATUS`(0x4D) 패킷 수신 시 레인 집합을 authoritative하게 갱신하고, 레인별 연결 여부를
 * 판정해 **바뀐 레인만** `tb_net_state`에 기록한다. 그 외 객체 코드는 로그만 남긴다 —
 * 상세 저장(tb_data_rcv 등)은 계획서 3.5절 "DB 쓰기 파이프라인"의 나머지 부분으로 후속 작업이다.
 */
@Component
class DefaultGatePacketHandler(
    private val registry: GateConnectionRegistryImpl,
) : GatePacketHandler {

    private val logger = LoggerFactory.getLogger(DefaultGatePacketHandler::class.java)

    override suspend fun handle(state: GateConnectionState, packet: GatePacket) {
        // ACK(0x07/0x08)는 별도 저장 대상 — 1차 스캐폴드는 로그만 남긴다.
        if (packet.command1 == SpeedGateProtocolConstants.Command1.SEND_ACK ||
            packet.command1 == SpeedGateProtocolConstants.Command1.REQUEST_ACK
        ) {
            logger.debug("커넥션[{}] ACK 수신: objectCode={}", state.dtlIp, packet.objectCode)
            return
        }

        if (packet.objectCode == SpeedGateProtocolConstants.ObjectCode.GATE_STATUS) {
            // 레인별 연결 여부를 레거시 `ClsPacketAnalyzer.IsNotConnected`와 동일한 규칙으로 판정한다.
            // 상태 패킷에 블록이 있다는 이유만으로 online=true를 기록하면, 컨트롤러가 슬롯만 잡아 두고
            // 실제 장비가 물려 있지 않은 레인까지 온라인으로 올라간다.
            val laneStates = PacketDiffer.laneConnectionStates(packet.raw)
            // 레인 집합을 교체하기 전에 이전 스냅샷을 먼저 떠 둔다 — replaceLaneNumbers가 캐시를
            // 정리해 버리면 "이번 패킷에서 사라진 레인"을 더 이상 알아낼 방법이 없다.
            val previousLanes = state.laneSnapshot()
            state.replaceLaneNumbers(laneStates.keys)

            // 이전 기록과 다른 레인만 DB에 쓴다(레거시 `ClsQuartzJobNetCheck`의 상태 전이 필터).
            var written = laneStates.count { (lane, online) ->
                registry.enqueueNetStateUpdateIfChanged(state, lane, online)
            }

            // 직전 패킷엔 있었지만 이번 패킷에는 없는 레인 — 장비가 레인 자체를 아예 보고하지 않은
            // 것이다. 이걸 offline으로 기록하지 않으면 tb_net_state가 예전 online 상태로 영영 남는다
            // (레인 수 축소, 빈 슬롯 전환 등). laneStates가 완전히 비어 있는 경우도 여기서 함께 처리된다.
            val missingLanes = previousLanes - laneStates.keys
            if (missingLanes.isNotEmpty()) {
                written += missingLanes.count { lane ->
                    registry.enqueueNetStateUpdateIfChanged(state, lane, online = false)
                }
                logger.info("커넥션[{}] 상태 패킷에서 사라진 레인을 offline 처리: {}", state.dtlIp, missingLanes)
            }

            if (written > 0) {
                logger.info(
                    "커넥션[{}] 연결 상태 전이 {}개 레인 기록: {}",
                    state.dtlIp, written, laneStates,
                )
            }
            val changes = PacketDiffer.diff(state.lastStatusPacket, packet.raw)
            if (changes.anyChanged) {
                state.lastStatusPacket = packet.raw
                logger.info(
                    "커넥션[{}] 상태 변경 감지: 레인={}, changedLanes={}",
                    state.dtlIp, laneStates.keys, changes.laneChanges.count { it.anyChanged },
                )
            }
        } else {
            logger.debug("커넥션[{}] objectCode={} 패킷 수신(상세 저장은 후속 작업)", state.dtlIp, packet.objectCode)
        }
    }
}
