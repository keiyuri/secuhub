package kr.co.securance.secuhub.server.connection

import kotlinx.coroutines.reactive.awaitFirstOrNull
import kr.co.securance.secuhub.common.exception.GateTaskRejectedException
import kr.co.securance.secuhub.domain.entity.NetState
import kr.co.securance.secuhub.domain.entity.NetStateId
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.server.db.GateDbWriteQueue
import kr.co.securance.secuhub.server.db.GateDbWriteTask
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import reactor.core.publisher.Mono
import java.net.InetAddress
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * [GateConnectionRegistry]의 기본 구현. [kr.co.securance.secuhub.server.tcp.GateTcpServer]/
 * `GateTcpClient`(CLIENT 모드, 후속 구현)가 커넥션을 등록/해제하는 데도 사용한다.
 *
 * 커넥션 키는 소켓 포트가 아니라 **디바이스 IP**다 — 재연결 시 소스 포트가 바뀌어도 하나의
 * 논리적 커넥션으로 취급해 레이스 컨디션을 원천 차단한다(계획서 3.3절).
 */
@Component
class GateConnectionRegistryImpl(
    private val netStateRepository: NetStateRepository,
    private val gateDetailRepository: GateDetailRepository,
    private val dbWriteQueue: GateDbWriteQueue,
) : GateConnectionRegistry {

    private val logger = LoggerFactory.getLogger(GateConnectionRegistryImpl::class.java)
    private val connections = ConcurrentHashMap<String, GateConnectionState>()

    /**
     * 이 백엔드 인스턴스의 IP — `tb_net_state.server_ip`(어느 서버가 이 상태를 보고했는지)에 쓴다.
     * 컨테이너/멀티 NIC 환경에서는 부정확할 수 있어 조회 실패 시 null로 남긴다 —
     * TODO(의도 확인): 클러스터 배치 시 설정 키 기반 인스턴스 식별자로 교체할 것.
     */
    private val localServerIp: String? = try {
        InetAddress.getLocalHost().hostAddress
    } catch (ex: Exception) {
        logger.warn("로컬 서버 IP를 확인할 수 없습니다 — server_ip를 비워 둡니다.", ex)
        null
    }

    /**
     * 새 커넥션을 등록한다. 같은 IP의 기존 커넥션이 있으면 (DB 오프라인 반영 없이) 먼저 닫는다 —
     * 새 소켓이 이미 살아있는 상태에서 옛 소켓의 종료 콜백이 뒤늦게 "오프라인"을 기록해 온라인
     * 상태를 덮어쓰는 레거시 버그 패턴을 피하기 위함(계획서 3.3절 재연결 레이스 가드).
     */
    fun register(state: GateConnectionState) {
        val previous = connections.put(state.dtlIp, state)
        if (previous != null && !previous.actor.isClosed) {
            previous.actor.close()
            logger.info("커넥션[{}] 재연결 감지 — 이전 커넥션을 교체합니다.", state.dtlIp)
        }
    }

    override fun allConnections(): Collection<GateConnectionState> = connections.values.toList()

    override fun findConnection(dtlIp: String): GateConnectionState? = connections[dtlIp]

    override suspend fun closeConnection(dtlIp: String, updateNetState: Boolean) {
        val state = connections.remove(dtlIp) ?: return
        state.actor.close()
        if (updateNetState) {
            state.laneSnapshot().forEach { lane -> enqueueNetStateUpdate(dtlIp, lane, online = false) }
        }
    }

    /**
     * [state]가 **아직 레지스트리에 등록된 바로 그 커넥션일 때만** 닫는다.
     *
     * 소켓 종료 콜백은 비동기라, 같은 IP로 재접속이 먼저 처리된 뒤에 옛 소켓의 종료 콜백이
     * 도착할 수 있다. 그때 IP만 보고 [closeConnection]을 부르면 살아있는 새 커넥션을 지우고
     * `tb_net_state`를 오프라인으로 덮어쓰게 된다(계획서 3.3절 재연결 레이스 가드).
     */
    suspend fun closeIfCurrent(state: GateConnectionState, updateNetState: Boolean = true) {
        if (!connections.remove(state.dtlIp, state)) {
            logger.debug("커넥션[{}] 종료 콜백 무시 — 이미 새 커넥션으로 교체됨.", state.dtlIp)
            return
        }
        state.actor.close()
        if (updateNetState) {
            state.laneSnapshot().forEach { lane -> enqueueNetStateUpdate(state.dtlIp, lane, online = false) }
        }
    }

    override fun sendToLane(dtlIp: String, dtlLaneNo: Int, packet: ByteArray): Boolean {
        val state = connections[dtlIp] ?: return false
        if (!state.ownsLane(dtlLaneNo) && state.hasAuthoritativeLaneInfo) return false
        return try {
            state.actor.submit {
                state.outbound.sendByteArray(Mono.just(packet)).then().awaitFirstOrNull()
            }
            true
        } catch (ex: GateTaskRejectedException) {
            logger.warn("커넥션[{}] 전송 거부(대기열 초과): lane={}", dtlIp, dtlLaneNo, ex)
            false
        }
    }

    /**
     * **상태가 바뀐 경우에만** `tb_net_state` 갱신을 큐에 넣는다(레거시 `ClsQuartzJobNetCheck`의
     * `_lastStatusCache` 패턴 — "이전 상태와 동일하면 DB write 생략").
     *
     * 상태 패킷은 폴링 주기마다 계속 들어오므로 무조건 갱신하면 값이 그대로인 UPDATE가
     * 디바이스 수만큼 반복된다. 판정 캐시는 [GateConnectionState]가 레인별로 들고 있다.
     *
     * 참고: 패킷 내용 변경 판정([kr.co.securance.secuhub.protocol.PacketDiffer.diff])은 재사용하지
     * 않는다 — 그쪽은 "센서/모터 등 상태 값이 바뀌었는가"이고 여기서 필요한 것은 "레인의 연결
     * 여부가 바뀌었는가"라 서로 다른 축이다. 값이 계속 요동쳐도 online 상태는 그대로일 수 있고,
     * 반대로 패킷이 완전히 동일해도 첫 수신이면 net_state는 기록되어야 한다.
     *
     * @return 실제로 큐에 넣었으면 true, 변경이 없어 생략했으면 false.
     */
    fun enqueueNetStateUpdateIfChanged(state: GateConnectionState, dtlLaneNo: Int, online: Boolean): Boolean {
        if (!state.markNetStateIfChanged(dtlLaneNo, online)) return false
        enqueueNetStateUpdate(
            dtlIp = state.dtlIp,
            dtlLaneNo = dtlLaneNo,
            online = online,
            // 최종 실패 시 낙관적 캐시를 되돌려 다음 상태 패킷에서 다시 시도되게 한다.
            onFailed = { state.forgetNetState(dtlLaneNo) },
        )
        return true
    }

    /** `tb_net_state` 갱신을 파티션 큐(3.5절)에 위임한다 — 디바이스 IP당 순서가 보장된다. */
    fun enqueueNetStateUpdate(dtlIp: String, dtlLaneNo: Int, online: Boolean, onFailed: (() -> Unit)? = null) {
        dbWriteQueue.enqueue(
            GateDbWriteTask(
                partitionKey = dtlIp,
                operationName = "UpdateNetState($dtlIp,$dtlLaneNo,$online)",
                onFailed = onFailed,
            ) {
                // tb_gate_dtl에서 loc_id/grp_id/dtl_id/dtl_type/dtl_no를 조회해 채운다.
                // loc_id/grp_id는 복합키의 일부라, 조회 실패 시 (0,0)으로 두면 원래 레인의
                // 진짜 위치/그룹과 무관한 "고아" 행이 하나 더 생긴다 — 등록되지 않은 레인이라는
                // 신호이므로 경고 로그로 남긴다.
                val gateDetail = gateDetailRepository.findByDtlIpAndDtlLaneNo(dtlIp, dtlLaneNo)
                if (gateDetail == null) {
                    logger.warn(
                        "tb_gate_dtl에 없는 레인[{}:{}] — tb_net_state를 loc_id/grp_id=0으로 기록합니다.",
                        dtlIp, dtlLaneNo,
                    )
                }
                val id = NetStateId(
                    dtlIp = dtlIp,
                    dtlLaneNo = dtlLaneNo,
                    locId = gateDetail?.location?.locId ?: 0,
                    grpId = gateDetail?.group?.grpId ?: 0,
                )
                val entity = netStateRepository.findById(id).orElseGet { NetState(id = id) }
                entity.dtlState = if (online) "Y" else "N"
                entity.dtlId = gateDetail?.dtlId
                entity.dtlType = gateDetail?.dtlType
                entity.dtlNo = gateDetail?.dtlNo
                entity.serverIp = localServerIp
                entity.checkTime = java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmm"))
                netStateRepository.save(entity)
                Unit
            },
        )
    }
}
