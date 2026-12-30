package kr.co.securance.secuhub.server.tcp

import kotlinx.coroutines.Deferred
import kr.co.securance.secuhub.protocol.GatePacket
import kr.co.securance.secuhub.protocol.PacketDiffer
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.server.config.ServerModeConfig
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.control.GateControlDispatcher
import kr.co.securance.secuhub.server.db.GatePacketPersister
import kr.co.securance.secuhub.server.db.OprStatusPersister
import kr.co.securance.secuhub.server.db.StatusSaveAction
import kr.co.securance.secuhub.server.db.StatusSaveRule
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 기본 패킷 핸들러 — 수신 패킷 1개의 전체 처리 흐름을 담당한다.
 *
 * 레거시 `SpeedServer.ProcessReceiveData`에 대응하며, 처리 순서는 다음과 같다.
 * 1. ACK 패킷(CMD1 0x07/0x08)은 `tb_data_rcv_ack`에 적재하고 종료한다(ACK에 ACK를 보내지 않는다).
 * 2. 대표 레인 번호를 구해 커넥션의 레인 집합에 **합집합으로만** 추가한다.
 * 3. `GATE_STATUS`(0x4D)이고 레인이 1개 이상 보고됐을 때만 레인 집합을 authoritative하게 교체한다
 *    (레인 0개 보고는 라우팅 교체를 건너뛴다 — 아래 문단 및 인라인 주석 참고). `tb_net_state` 온라인/
 *    오프라인 기록은 레인 보고 여부와 무관하게 항상 최신화한다.
 * 4. 상태 패킷은 [StatusSaveRule]에 따라 새 행 저장·갱신·보류로 나누고, 그 외 패킷은 항상 저장한다.
 * 5. **변경 여부와 무관하게 항상 ACK를 회신한다.**
 *
 * 5번은 레거시의 실제 버그를 명시적으로 되풀이하지 않기 위한 것이다 — 레거시는 "변경 없음"
 * 분기의 `return`이 메서드 전체를 빠져나가 정상 운영 중 대부분의 주기 상태 패킷에 ACK가 전혀
 * 나가지 않았다(`SpeedServer.cs:841` 주석 참고). 여기서는 ACK 전송을 [handle]의 마지막에 두고
 * 중간 분기는 조기 종료하지 않는 구조로 만들어 구조적으로 재발을 막는다.
 *
 * `GATE_STATUS`(0x4D) 패킷 수신 시(레인이 1개 이상 보고된 경우) 레인 집합을 authoritative하게
 * 갱신하고 `tb_net_state`를 온라인/오프라인으로 기록한다. 같은 패킷 끝에 로그 엔트리가 이어 붙어
 * 있으면(레거시 검증 결과 —
 * [GateLogService] 클래스 KDoc "레이아웃 정정" 참고) [GateLogService.handleEmbedded]에 위임해
 * 저장한다(계획서 3.8절, 신규 설계). 문서상 정의된 독립 `GATE_LOG`(0x61) ObjectCode도 하위 호환
 * 경로로 계속 지원한다([GateLogService.handle]). 그 외 객체 코드는 로그만 남긴다 — 상세 저장
 * (tb_data_rcv 등)은 `GatePacketPersister`가 담당한다.
 */
@Component
class DefaultGatePacketHandler(
    private val registry: GateConnectionRegistryImpl,
    private val persister: GatePacketPersister,
    private val controlDispatcher: GateControlDispatcher,
    private val gateLogService: GateLogService,
    private val oprStatusPersister: OprStatusPersister,
    private val config: ServerModeConfig = ServerModeConfig(),
    private val clock: Clock = Clock.systemDefaultZone(),
) : GatePacketHandler {

    private val logger = LoggerFactory.getLogger(DefaultGatePacketHandler::class.java)

    override suspend fun handle(state: GateConnectionState, packet: GatePacket) {
        // 1. 게이트가 보낸 ACK — 저장만 하고 종료(회신 대상이 아니다).
        // 로그 요청의 응답(08/0x61)은 응답 형식이지만 로그를 담고 있어 저장 경로로 보낸다.
        val isLogReply = packet.command1 == SpeedGateProtocolConstants.Command1.REQUEST_ACK &&
            packet.objectCode == SpeedGateProtocolConstants.ObjectCode.GATE_LOG
        if (!isLogReply && (
                packet.command1 == SpeedGateProtocolConstants.Command1.SEND_ACK ||
                    packet.command1 == SpeedGateProtocolConstants.Command1.REQUEST_ACK
                )
        ) {
            val trackedLane = state.pollSentLane(packet.objectCode)
            val laneNo = trackedLane ?: state.primaryLaneInfo?.dtlLaneNo ?: 1
            state.ensureLaneKnown(laneNo)
            persister.persistAck(state, packet.raw, laneNo)

            // 제어 명령(0x4C)에 대한 ACK면 디스패처에 알려 `chk_yn`을 확정하게 한다.
            // 여기서는 메모리 플래그만 세우고 DB는 건드리지 않는다 — 통신 스레드에서 DB I/O를
            // 수행하던 레거시 H-4 패턴을 재현하지 않기 위함(실제 갱신은 SendControlJob 스레드).
            // 0x4C 외의 명령(모터/타임존)은 우리가 실제로 보낸 기록이 있을 때만 확정한다.
            // 실패·재전송 응답은 확정하지 않는다 — 타임아웃 경로가 재전송하거나 실패 처리한다.
            val isControlAck = packet.objectCode == SpeedGateProtocolConstants.ObjectCode.GATE_SETTING ||
                trackedLane != null
            if (isControlAck) {
                val rejected = isRejectedAck(packet)
                val confirmed = when {
                    trackedLane != null -> state.settleAck(packet.objectCode, trackedLane, rejected)
                    rejected -> emptyList()
                    else -> listOf(laneNo)
                }
                confirmed.forEach { controlDispatcher.onDeviceControlAck(state.dtlIp, it) }
            }

            logger.debug("커넥션[{}] ACK 수신: objectCode=0x{}", state.dtlIp, "%02X".format(packet.objectCode))
            return
        }

        // 2. 대표 레인 번호 — 합집합 추가만 한다(레거시 H-3: 여기서 교체하면 다중 레인 소켓의
        //    레인 집합이 대표 레인 1개로 축소되어 제어 명령이 특정 레인에 전달되지 않는다).
        val laneNo = representativeLaneNo(state, packet)
        state.ensureLaneKnown(laneNo)

        val isStatusPacket = packet.objectCode == SpeedGateProtocolConstants.ObjectCode.GATE_STATUS

        // 상태 블록 없이 로그만 실은 상태 패킷. 레인 정보가 없는 것이지 레인이 사라진 것이 아니므로 연결 상태와 상태 저장은
        // 건드리지 않고 로그만 처리한다(빈 패킷과 같이 보면 게이트 전체가 오프라인으로 기록된다).
        val isLogsOnly = isStatusPacket && packet.dataCount > 0 && PacketDiffer.statusBlockCountOf(packet.raw) == 0

        // 3. 0x4D 상태 패킷만 레인 집합을 authoritative하게 교체한다(레거시 H-1/H-3).
        if (isStatusPacket && !isLogsOnly) {
            val laneOffsets = PacketDiffer.laneOffsetsOf(packet.raw)
            val lanes = laneOffsets.keys.toList()

            // 레인 라우팅(sendToLane 대상 판단)은 패킷에 보고된 레인 전체를 그대로 쓴다 — 아래
            // net_state(온라인 표시)와는 목적이 달라, 센서가 일시적으로 끊겼다고 제어 대상에서
            // 빼면 안 된다.
            //
            // [Codex 적대적 리뷰 지적, 2026-08-28] `lanes`가 비어 있을 때도 무조건
            // `replaceLaneNumbers(emptyList())`를 호출하면, `hasAuthoritativeLaneInfo`가 true로
            // 세워지고 레인 집합이 비므로 `GateConnectionRegistryImpl.sendToLane`의
            // `!state.ownsLane(dtlLaneNo) && hasAuthoritativeLaneInfo` 가드에 걸려 **이 장치로 향하는
            // 모든 레인 지정 제어 명령이 즉시 전부 거부**된다. 장치 재기동, 손상된 패킷, 일시적인
            // 레인 수 0 오보고 단 한 번만으로 다음 정상 상태 패킷이 올 때까지 그 게이트의 원격
            // 제어(예: 비상 개방)가 완전히 막힐 수 있다 — 프로토콜에 "이 값이 확정된 구성 변경인지
            // 일시적 이상인지" 구분할 필드가 없는 이상, 라우팅 정보를 되돌릴 수 없는 authoritative
            // 상태로 성급히 굳히면 안 된다.
            //
            // 그래서 `lanes.isNotEmpty()`일 때만 라우팅을 교체한다 — 레인이 실제로 보고된 상태
            // 패킷만 신뢰하고, 빈 보고는 라우팅 관점에서는 무시한다(직전까지 알려진 레인 구성을
            // 그대로 유지해 제어 시도 자체는 계속 가능하게 둔다. 물리적으로 진짜 레인이 없다면 전송을
            // 시도해도 장치가 응답하지 않아 ACK 타임아웃으로 자연히 실패할 뿐이다 — "장애 원인
            // 불명확"이 "명령 자체가 거부됨"보다 훨씬 안전한 실패 모드다). 반대로 아래 온라인/오프라인
            // net_state 갱신은 이 조건과 무관하게 항상 수행한다 — 대시보드 표시 정확성(레인이
            // 사라지면 오프라인으로 보여야 함)은 라우팅 가용성만큼 되돌릴 수 없는 리스크가 아니고,
            // 빈 보고가 반복되면(예: 실제로 레인이 사라짐) 매 패킷마다 다시 오프라인으로 수렴하므로
            // 일시적 글리치의 대가가 "제어 명령 전면 차단"이 아니라 "짧은 대시보드 깜빡임" 정도로
            // 끝난다.
            if (lanes.isNotEmpty()) {
                state.replaceLaneNumbers(lanes)
            }

            // net_state(온라인 여부)는 "레인이 패킷에 보고됐는지"가 아니라 "레인 블록의 실제
            // 센서 값이 살아있는지"까지 확인한다(레거시 `ClsPacketAnalyzer.IsNotConnected` 대응,
            // 어드버서리얼 리뷰 지적 — 레거시는 있었지만 신규 구현에서 누락돼 있었다). 게이트가
            // 레인 슬롯을 계속 보고해도 물리 센서가 분리되면 나머지 바이트가 전부 0으로 오므로,
            // 단순 존재 여부만 보면 실제로는 끊긴 레인이 대시보드에 계속 온라인으로 표시된다.
            // 레인이 아예 보고되지 않으면(`laneOffsets`가 비어 있으면) currentLaneSet은 자연히
            // 빈 집합이 되어, 아래 로직이 이전에 온라인이던 레인 전부를 오프라인으로 전이시킨다.
            //
            // [레거시와의 의도적 차이] 레거시 SpeedServer.cs(라인 1096~1141)는 이 검사를
            // `iLaneCntForNet > 1`(다중 레인)일 때만 적용했다 — 단일 레인 게이트는 이 지점에서
            // net_state를 아예 건드리지 않고, ClsQuartzJobReqStatus의 주기적 TCP 소켓 생존 폴링
            // 결과만으로 온라인/오프라인을 판정했다(TCP 생존=레인 생존으로 취급). 재검토 시 이
            // 차이를 발견해 사용자에게 확인했고, "레인 수와 무관하게 항상 isLaneConnected를
            // 적용"하는 현재 동작을 그대로 유지하기로 결정했다 — 물리 센서 분리를 TCP 연결
            // 생존 여부보다 더 빠르고 정확하게 감지할 수 있어 레거시보다 개선된 동작으로 판단.
            val currentLaneSet = laneOffsets.filterValues { offset -> PacketDiffer.isLaneConnected(packet.raw, offset) }.keys

            // 상태 전이(오프라인→온라인) 시에만 net_state를 큐잉한다(적대적 리뷰 지적) — 매 폴링마다
            // 전 레인을 무조건 다시 쓰면 DB 쓰기 큐(샤드당 1000)가 대수/레인 수가 많을 때 곧바로
            // 포화되어 오히려 조용히 드롭당한다. 이미 온라인으로 기록한 레인은 다시 쓰지 않고,
            // 새로 나타난 레인(최초 접속 또는 재연결로 온라인 집합에 없던 레인)만 기록한다.
            //
            // 축소된 레인도 함께 처리해야 한다(적대적 리뷰 재지적) — authoritative 상태 패킷의
            // 레인 집합이 줄어들면(레인 일부만 내려가는 경우) 사라진 레인은 온라인 상태로 영구히
            // 남아 대시보드가 실제 구성과 어긋난다. lanes가 비어 있지 않은 한 그 레인은
            // laneSnapshot(위 replaceLaneNumbers로 이미 교체됨)에서도 빠지므로 커넥션 종료 시의
            // 오프라인 일괄 처리 대상에도 잡히지 않는다(레인 수 0 보고는 위에서 replaceLaneNumbers를
            // 건너뛰므로 laneSnapshot이 아니라 여기 currentLaneSet/onlineLanesRecorded 비교로만
            // 오프라인 전이가 이뤄진다). 사라진 레인을 여기서 명시적으로 오프라인 처리하고
            // onlineLanesRecorded에서도 제거해야, 그 레인이 나중에 다시 나타났을 때도 "새로 나타난
            // 레인"으로 인식되어 온라인 갱신이 정상적으로 다시 큐잉된다. (센서만 끊겨 currentLaneSet에서
            // 빠진 레인도 동일하게 오프라인으로 전이된다.)
            val newlyOnlineLanes = currentLaneSet - state.onlineLanesRecorded
            val newlyOfflineLanes = state.onlineLanesRecorded - currentLaneSet
            // 큐잉보다 먼저 확정한다 — 큐잉에 실패한 레인은 registry가 여기서 다시 되돌린다.
            if (newlyOnlineLanes.isNotEmpty() || newlyOfflineLanes.isNotEmpty()) {
                state.onlineLanesRecorded = currentLaneSet
            }
            if (newlyOnlineLanes.isNotEmpty()) {
                // state를 이미 들고 있으므로 캐시 조회 오버로드로 넘긴다 — dtlIp만 넘기면 매 레인마다
                // tb_gate_dtl을 재조회하는 오버로드로 빠져, 캐시를 만든 취지(레거시 M-8 N+1 제거)가
                // 무색해진다(2026-08-13 Opus 전체 리뷰 지적).
                // 이 전이를 유발한 원본 상태 패킷(packet.raw)을 tb_net_state.snd_raw에 함께 남긴다
                // (2026-09-07 사용자 요청 — 레거시 usp_net_check_data는 항상 채웠지만 신규 서버
                // 경로는 원시 바이트를 넘기지 않아 이 컬럼이 항상 NULL이었다).
                newlyOnlineLanes.forEach { lane -> registry.enqueueNetStateUpdate(state, lane, online = true, rawPacket = packet.raw) }
            }
            if (newlyOfflineLanes.isNotEmpty()) {
                newlyOfflineLanes.forEach { lane -> registry.enqueueNetStateUpdate(state, lane, online = false, rawPacket = packet.raw) }
            }
        }

        var logsStored: Deferred<Unit>? = null

        // 4. 상태 패킷은 저장 규칙(StatusSaveRule)대로, 그 외 패킷은 항상 저장한다
        //    (설정/모터/스케줄/휴일은 저빈도이고 내용 자체가 곧 변경 이벤트다).
        if (isStatusPacket) {
            if (!isLogsOnly) saveStatus(state, packet, laneNo)

            // 로그 엔트리는 GATE_STATUS 패킷 끝에 이어 붙어 온다(레거시 SpeedServer.cs 검증 결과 —
            // GateLogService 클래스 KDoc "레이아웃 정정" 참고). 헤더의 DATA_COUNT 필드가 곧 로그
            // 건수이며, 상태 저장 여부와 무관하게 로그는 항상 확인한다 — 레거시도
            // IsLogChanged를 상태 변경과 별개로 판단했다.
            if (packet.dataCount > 0) {
                val laneCount = PacketDiffer.statusBlockCountOf(packet.raw)
                val logStart = SpeedGateProtocolConstants.HEADER_LENGTH +
                    SpeedGateProtocolConstants.DATA_INFO_LENGTH +
                    laneCount * SpeedGateProtocolConstants.STATUS_DATA_LENGTH
                logsStored = gateLogService.handleEmbedded(state.dtlIp, packet.raw, logStart, packet.dataCount)
            }
        } else if (packet.objectCode == SpeedGateProtocolConstants.ObjectCode.GATE_LOG) {
            logsStored = gateLogService.handle(state.dtlIp, packet)
        } else {
            persister.persistReceivedPacket(state, packet, laneNo)
        }

        // 5. ACK 회신 — 변경이 없어도 반드시 보낸다. 소켓 write는 커넥션 액터 체인에서 수행되므로
        //    (registry.sendRaw) DB 쓰기 워커나 다른 커넥션을 막지 않는다(레거시 H-4).
        // 로그가 실린 패킷은 DB나 보존 파일에 남은 뒤에 회신한다 — 장비는 ACK받은 로그를 다시 보내지
        // 않으므로, 먼저 회신하면 저장 전에 프로세스가 죽을 때 출입 기록이 사라진다. 회신이 빠지면
        // 장비가 다시 보낼 수 있고, 로그 저장은 중복에 안전하다. 완료를 기다리지 않아 수신은 멈추지 않는다.
        val stored = logsStored
        if (isLogReply) return
        if (stored == null) {
            sendAck(state, packet)
        } else {
            stored.invokeOnCompletion { failure ->
                if (failure == null) {
                    sendAck(state, packet)
                } else {
                    logger.error("커넥션[{}] 로그를 남기지 못해 ACK를 보내지 않습니다.", state.dtlIp, failure)
                }
            }
        }
    }

    private fun sendAck(state: GateConnectionState, packet: GatePacket) {
        val ack = try {
            state.codec.buildAck(packet.objectCode)
        } catch (ex: IllegalArgumentException) {
            logger.error("커넥션[{}] ACK 패킷 생성 실패: objectCode=0x{}", state.dtlIp, "%02X".format(packet.objectCode), ex)
            return
        }
        if (!registry.sendRaw(state, ack)) {
            // 전송 자체가 이뤄지지 않은 경우 — 장비는 ACK를 못 받아 같은 패킷을 재전송하며 포화를
            // 심화시킬 수 있으므로 반드시 가시화한다(레거시 SendAckData의 체인 거부 로깅과 동일 취지).
            logger.warn("커넥션[{}] ACK 전송이 거부되었습니다: objectCode=0x{}", state.dtlIp, "%02X".format(packet.objectCode))
        }
    }

    /** 저장 규칙([StatusSaveRule])에 따라 상태를 새 행으로 저장하거나 마지막 행을 갱신한다. */
    private fun saveStatus(state: GateConnectionState, packet: GatePacket, laneNo: Int) {
        val now = LocalDateTime.now(clock)
        val nowMillis = clock.millis()
        // 날짜가 바뀌면 같은 상태라도 한 번은 저장한다. 고장 난 채 상태가 바뀌지 않는 장치는 새 행이 없어,
        // 조회 기간(7일)이 지나면 고장이 이어지는데도 대시보드에서 사라진다.
        val decision = StatusSaveRule.decide(
            state.lastStatusPacket, state.lastStatusDate, state.lastStatusSavedAtMillis, packet.raw, now, nowMillis,
            StatusSaveRule.intervalFor(state.dtlIp, config.statusSaveIntervalMinutes),
        )
        state.deferStatusSave(if (decision.deferred) deferredSave(state, packet.raw, laneNo, now.toLocalDate()) else null)
        if (decision.action != StatusSaveAction.NONE) {
            state.lastStatusPacket = packet.raw
            state.lastStatusDate = now.toLocalDate()
            state.lastStatusSavedAtMillis = nowMillis
        }
        if (decision.action == StatusSaveAction.INSERT) {
            // persistReceivedPacket이 돌려주는 Deferred를 persistStatusAnalysis에 그대로
            // 넘긴다(코드 리뷰 지적 D-1) — 그래야 분석 행의 rcv_id가 "가장 최근 행"이 아니라
            // 정확히 이번 패킷의 원시 INSERT 결과를 가리킨다(GatePacketPersister.resolveRcvId
            // KDoc 참고).
            val rcvIdDeferred = persister.persistReceivedPacket(state, packet, laneNo)
            state.lastStatusRcvId = rcvIdDeferred
            // 원시 저장과 분석 적재를 한 지점에서 함께 호출한다 — 레거시는 원시 INSERT의 DB
            // 트리거가 분석을 수행해 "저장은 됐는데 분석은 안 된" 상태를 추적할 수 없었다.
            persister.persistStatusAnalysis(state, packet.raw, rcvIdDeferred)
            // 통행량 집계(tb_opr_status, 2026-08-12 B6) — 레거시 usp_process_status 이식.
            // errType과 무관하게 항상 반영한다(장애 여부와 통행량 집계는 별개).
            oprStatusPersister.persistOprStatus(state, packet.raw)
            logger.debug("커넥션[{}] 상태 변경 저장: lane={}", state.dtlIp, laneNo)
        } else if (decision.action == StatusSaveAction.UPDATE) {
            updateStatus(state, packet.raw, laneNo)
        } else {
            persister.observeUnchangedStatus(state, packet.raw)
        }
    }

    /** 같은 데이터이므로 새 행을 만들지 않고 마지막 상태 행과 집계만 최신 값으로 맞춘다. */
    private fun updateStatus(state: GateConnectionState, raw: ByteArray, laneNo: Int) {
        state.lastStatusRcvId = persister.persistStatusUpdate(state, raw, laneNo)
        oprStatusPersister.persistOprStatus(state, raw)
    }

    /** 날짜가 넘어간 뒤 쓰면 어제 통행이 오늘 행으로 남는다. 누계는 다음 저장이 이어받으므로 건너뛴다. */
    private fun deferredSave(state: GateConnectionState, raw: ByteArray, laneNo: Int, date: LocalDate): () -> Unit = {
        if (LocalDate.now(clock) == date) updateStatus(state, raw, laneNo)
    }

    /**
     * 패킷의 대표 레인 번호를 구한다.
     *
     * 상태 패킷은 첫 레인 상태 블록의 첫 바이트가 레인 번호다. 그 외 패킷은 레인 정보를
     * 신뢰할 수 없으므로 커넥션 캐시의 대표 레인을 쓰고, 그것마저 없으면 1로 둔다
     * (레거시도 파싱 실패 시 기본값 1을 사용했다).
     */
    private fun representativeLaneNo(state: GateConnectionState, packet: GatePacket): Int {
        if (packet.objectCode == SpeedGateProtocolConstants.ObjectCode.GATE_STATUS) {
            PacketDiffer.laneNumbersOf(packet.raw).firstOrNull { it > 0 }?.let { return it }
        }
        return state.primaryLaneInfo?.dtlLaneNo ?: 1
    }

    /**
     * 장비가 명령을 거부(0x03)했거나 재전송을 요청(0x02)한 ACK인지 판별한다. Result 바이트는
     * `Snd Ack(0x07)`, 32바이트, Data Info Len 0 형식에만 있다 — 날짜가 실린 38바이트 ACK는 성공으로 본다.
     */
    private fun isRejectedAck(packet: GatePacket): Boolean {
        val raw = packet.raw
        if (packet.command1 != SpeedGateProtocolConstants.Command1.SEND_ACK) return false
        if (raw.size != RESULT_ACK_LENGTH || raw[SpeedGateProtocolConstants.HeaderOffset.DATA_INFO_LENGTH] != 0.toByte()) return false
        val result = raw[SpeedGateProtocolConstants.HEADER_LENGTH]
        return result == SpeedGateProtocolConstants.AckResult.RESEND || result == SpeedGateProtocolConstants.AckResult.FAIL
    }

    private companion object {
        /** Header(27) + Result(1) + Tail(4). */
        const val RESULT_ACK_LENGTH = 32
    }
}
