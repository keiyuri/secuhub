package kr.co.securance.secuhub.server.connection

import kotlinx.coroutines.Deferred
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.domain.repository.GateLaneInfo
import kr.co.securance.secuhub.protocol.GateProtocolCodec
import kr.co.securance.secuhub.protocol.PacketReassembler
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * 커넥션(디바이스 IP) 1개의 런타임 상태.
 *
 * 레거시 `ClsAsyncObj`에 대응한다. 연결 방향(SERVER/CLIENT)에 관계없이 동일한 구조를 쓴다 —
 * 어느 쪽이 소켓을 열었는지는 이 클래스가 몰라도 되며, [GateConnectionRegistry]가 IP로만 다룬다.
 */
class GateConnectionState(
    val dtlIp: String,
    val gateTypeCode: Int,
    val codec: GateProtocolCodec,
    val connection: Connection,
    val outbound: NettyOutbound,
    val actor: GateConnectionActor,
    /**
     * 연결 수립 시 `tb_gate_dtl`에서 **1회만** 조회해 캐시한 이 IP의 전체 레인 식별 정보.
     *
     * 레거시 `ClsAsyncObj.GateLaneInfo`(M-8 성능 수정)에 대응한다. 수신 패킷마다 loc_id/grp_id를
     * 재조회하면 고빈도 경로에서 N+1 조회가 발생하므로, DB 쓰기 작업은 이 캐시 값만 사용한다.
     */
    val laneInfo: List<GateLaneInfo> = emptyList(),
) {
    /** 레인 번호로 캐시된 식별 정보를 찾는다. `tb_gate_dtl`에 등록되지 않은 레인이면 null. */
    /** 전송 기록을 ACK와 맞춰 보는 시간. 등록할 때 설정된 ACK 타임아웃으로 바뀐다. */
    @Volatile
    var ackTtlNanos: Long = DEFAULT_ACK_TTL_NANOS

    fun laneInfoOf(dtlLaneNo: Int): GateLaneInfo? = laneInfo.firstOrNull { it.dtlLaneNo == dtlLaneNo }

    /**
     * 대표 레인 정보(가장 낮은 레인 번호). 레인 번호를 아직 특정하지 못한 시점의
     * loc_id/grp_id fallback으로 쓴다 — 같은 IP의 모든 레인은 동일한 위치/그룹에 속한다.
     */
    val primaryLaneInfo: GateLaneInfo? get() = laneInfo.firstOrNull()

    /** 채널이 살아있는지(레거시 `Socket.Poll` 대응) — `NetCheckJob`(securance-scheduler)이 사용. */
    val isChannelActive: Boolean
        get() = connection.channel().isActive

    /**
     * 이 소켓이 실어나르는 레인 번호 집합(최대 32개, 계획서 3.2절).
     *
     * **원자적 교체(적대적 리뷰에서 지적)**: 예전에는 `ConcurrentHashMap.newKeySet()`에
     * `clear()` 후 `addAll()`을 호출했는데, 개별 연산은 스레드 안전해도 그 사이(clear~addAll)에
     * 집합이 "일시적으로 빈 상태"로 관측될 수 있었다 — 그 창에서 `sendToLane`이 제어 명령을
     * 침묵 드롭하거나, `laneSnapshot()`이 빈 집합을 반환해 `finalizeClose`가 오프라인 net_state
     * 갱신을 하나도 큐잉하지 못하는 문제가 있었다. `AtomicReference<Set<Int>>`로 바꿔 교체를
     * 항상 단일 원자적 스왑(또는 CAS)으로 수행한다.
     */
    private val laneNumbersRef = AtomicReference<Set<Int>>(emptySet())

    /**
     * `0x4D`(GATE_STATUS) 패킷으로 레인 집합을 한 번이라도 authoritative하게 교체했는지 여부.
     * 그 전까지는 다른 패킷으로 레인 번호를 알게 되어도 union-add만 허용한다(계획서 3.2절 —
     * 레인 집합이 부분 정보로 축소되어 제어 명령이 특정 레인에 전달되지 않는 레거시 버그 재발 방지).
     */
    @Volatile
    var hasAuthoritativeLaneInfo: Boolean = false
        private set

    val reassembler: PacketReassembler = codec.newReassembler()

    @Volatile // 저장 실패 콜백(DB 쓰기 스레드)이 비운다.
    var lastStatusPacket: ByteArray? = null

    /** [lastStatusPacket]을 저장한 날짜. 이 커넥션의 액터 안에서만 읽고 쓴다. */
    var lastStatusDate: LocalDate? = null

    /** [lastStatusPacket]을 저장한 시각(밀리초). 이 커넥션의 액터 안에서만 읽고 쓴다. */
    var lastStatusSavedAtMillis: Long = 0

    /** 마지막 상태를 담은 `tb_data_rcv` 행. 같은 데이터면 이 행을 갱신한다. 연결 종료 저장도 쓴다. */
    @Volatile
    var lastStatusRcvId: Deferred<Long?>? = null

    /** 아직 DB에 쓰지 않은 마지막 상태의 저장 작업. 연결 종료(다른 스레드)와 겹쳐도 한 번만 실행한다. */
    private val pendingStatusSave = AtomicReference<(() -> Unit)?>(null)

    fun deferStatusSave(save: (() -> Unit)?) = pendingStatusSave.set(save)

    /** 연결이 끝날 때 미뤄 둔 상태를 마저 저장한다. */
    fun flushStatusSave() {
        pendingStatusSave.getAndSet(null)?.invoke()
    }

    /**
     * `DefaultGatePacketHandler`가 이미 온라인으로 net_state에 기록한 레인 캐시(적대적 리뷰 지적:
     * 상태 패킷마다 무조건 전 레인을 다시 enqueue하면 DB 쓰기 큐가 폴링 주기마다 포화됨).
     * [lastStatusPacket]과 마찬가지로 이 커넥션의 액터(순차 실행) 안에서만 읽고 쓰므로 동기화가
     * 필요 없다 — 단, 액터 밖에서 접근하는 코드를 추가하려면 반드시 동기화 수단을 함께 넣어야 한다.
     */
    @Volatile
    var onlineLanesRecorded: Set<Int> = emptySet()

    fun laneSnapshot(): Set<Int> = laneNumbersRef.get()

    /** `0x4D` 상태 패킷 수신 시 호출 — 레인 집합을 authoritative하게 교체한다(단일 원자적 스왑). */
    fun replaceLaneNumbers(lanes: Collection<Int>) {
        laneNumbersRef.set(lanes.toSet())
        hasAuthoritativeLaneInfo = true
    }

    /** `0x4D` 이외의 패킷에서 레인 번호를 알게 됐을 때 호출 — 축소 없이 추가만 한다(CAS 루프). */
    fun ensureLaneKnown(lane: Int) {
        while (true) {
            val current = laneNumbersRef.get()
            if (lane in current) return
            if (laneNumbersRef.compareAndSet(current, current + lane)) return
        }
    }

    fun ownsLane(lane: Int): Boolean = lane in laneNumbersRef.get()

    /**
     * 이 커넥션으로 보낸 레인 번호의 FIFO 대기열(Codex 리뷰 P1 대응).
     *
     * SpeedGate 프로토콜의 ACK 프레임에는 어떤 명령에 대한 응답인지 식별할 필드가 전혀 없다
     * (Header + 7바이트 타임싱크 DataInfo + Tail뿐 — [kr.co.securance.secuhub.protocol.SpeedGatePacketCodec.buildAck]
     * 참고). 유일하게 신뢰할 수 있는 단서는 "이 소켓은 TCP라 순서가 보장되고, 장비는 받은 순서대로
     * 처리·응답한다"는 가정뿐이다 — 이 큐가 그 가정을 코드로 표현한다.
     *
     * 소켓에 쓰기 직전([kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl.sendToLane])에
     * [recordSentLane]으로 채우고, ACK 수신 시점([kr.co.securance.secuhub.server.tcp.DefaultGatePacketHandler])에
     * [pollSentLane]으로 하나씩 꺼내 상관시킨다. 이전에는 ACK의 대상 레인을 항상 [primaryLaneInfo]
     * (사실상 "대표 레인 고정")로 귀속시켜, 다중 레인 소켓에서 레인 2로 보낸 명령의 ACK가 레인 1의
     * 것으로 잘못 확인 처리되고 레인 2의 명령은 계속 재전송되다 실패 확정되는 문제가 있었다.
     * 같은 레인에 명령을 연속 발행하면 첫 ACK가 그중 어느 것에 대한 응답인지까지는 여전히 구분하지
     * 못하지만(프로토콜 자체의 한계), 최소한 **다른 레인**으로 잘못 귀속되는 일은 없앤다.
     */
    private val sentLaneQueue = ConcurrentLinkedQueue<SentCommand>()

    private data class SentCommand(val laneNo: Int, val objectCode: Byte, val sentAtNanos: Long)

    /** 소켓에 쓰기 직전에 호출 — 큐가 무한히 자라지 않도록 상한을 둔다. */
    @Synchronized
    fun recordSentLane(
        dtlLaneNo: Int,
        objectCode: Byte = SpeedGateProtocolConstants.ObjectCode.GATE_SETTING,
        nowNanos: Long = System.nanoTime(),
    ) {
        dropExpired(nowNanos)
        heldLanes[objectCode]?.remove(dtlLaneNo)
        // 같은 명령의 재전송은 이전 기록을 대체한다 — 남겨 두면 다음 ACK가 옛 항목에 걸린다.
        sentLaneQueue.removeIf { it.laneNo == dtlLaneNo && it.objectCode == objectCode }
        sentLaneQueue.add(SentCommand(dtlLaneNo, objectCode, nowNanos))
        while (sentLaneQueue.size > MAX_TRACKED_SENDS) {
            sentLaneQueue.poll()
        }
    }

    /**
     * ACK와 같은 [objectCode]로 가장 오래전에 보낸 레인을 꺼낸다. 추적된 전송이 없으면 null.
     * ACK가 유실된 기록이 남으면 다른 레인의 ACK를 가로채므로, ACK 대기 시간을 넘긴 항목은 버린다.
     */
    @Synchronized
    fun pollSentLane(
        objectCode: Byte = SpeedGateProtocolConstants.ObjectCode.GATE_SETTING,
        nowNanos: Long = System.nanoTime(),
    ): Int? {
        dropExpired(nowNanos)
        val match = sentLaneQueue.firstOrNull { it.objectCode == objectCode } ?: return null
        return if (sentLaneQueue.remove(match)) match.laneNo else null
    }

    /**
     * ACK에는 레인 정보가 없어 하나라도 유실되면 순서 대응이 밀린다. 그래서 같은 명령을 기다리는
     * 레인이 남아 있는 동안은 확정을 미루고, 모두 응답했을 때 한꺼번에 돌려준다.
     */
    @Synchronized
    fun settleAck(objectCode: Byte, laneNo: Int, rejected: Boolean, nowNanos: Long = System.nanoTime()): List<Int> {
        val held = heldLanes.getOrPut(objectCode) { LinkedHashSet() }
        if (!rejected) held.add(laneNo)
        lastAckNanos[objectCode] = nowNanos
        if (sentLaneQueue.any { it.objectCode == objectCode }) return emptyList()
        heldLanes.remove(objectCode)
        return held.sorted()
    }

    private fun dropExpired(nowNanos: Long) {
        val expired = sentLaneQueue.filter { nowNanos - it.sentAtNanos > ackTtlNanos }
        if (expired.isEmpty()) return
        sentLaneQueue.removeAll(expired.toSet())
        for (objectCode in expired.map { it.objectCode }.distinct()) {
            if (heldLanes.remove(objectCode) == null) continue
            // 보류 중이던 ACK가 어느 레인 것인지 알 수 없다 — 그 ACK보다 먼저 보낸 기록도 버려
            // 재전송에 맡긴다.
            val ackedAt = lastAckNanos[objectCode] ?: continue
            sentLaneQueue.removeIf { it.objectCode == objectCode && it.sentAtNanos <= ackedAt }
        }
    }

    private val heldLanes = HashMap<Byte, LinkedHashSet<Int>>()
    private val lastAckNanos = HashMap<Byte, Long>()

    companion object {
        /** 이 상한을 넘는 오래된 미확인 전송 기록은 버린다(장기 가동 시 메모리 누수 방지). */
        private const val MAX_TRACKED_SENDS = 64

        /** ACK 타임아웃(`securance.control.ack-timeout-seconds`) 기본값과 같다. */
        private const val DEFAULT_ACK_TTL_NANOS = 10_000_000_000L
    }
}
