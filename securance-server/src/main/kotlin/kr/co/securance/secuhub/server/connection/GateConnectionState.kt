package kr.co.securance.secuhub.server.connection

import kr.co.securance.secuhub.protocol.GateProtocolCodec
import kr.co.securance.secuhub.protocol.PacketReassembler
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import java.util.concurrent.ConcurrentHashMap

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
) {
    /** 채널이 살아있는지(레거시 `Socket.Poll` 대응) — `NetCheckJob`(securance-scheduler)이 사용. */
    val isChannelActive: Boolean
        get() = connection.channel().isActive

    /** 이 소켓이 실어나르는 레인 번호 집합(최대 32개, 계획서 3.2절). */
    private val laneNumbers = ConcurrentHashMap.newKeySet<Int>()

    /**
     * `0x4D`(GATE_STATUS) 패킷으로 레인 집합을 한 번이라도 authoritative하게 교체했는지 여부.
     * 그 전까지는 다른 패킷으로 레인 번호를 알게 되어도 union-add만 허용한다(계획서 3.2절 —
     * 레인 집합이 부분 정보로 축소되어 제어 명령이 특정 레인에 전달되지 않는 레거시 버그 재발 방지).
     */
    @Volatile
    var hasAuthoritativeLaneInfo: Boolean = false
        private set

    val reassembler: PacketReassembler = codec.newReassembler()

    @Volatile
    var lastStatusPacket: ByteArray? = null

    /**
     * 레인별로 **마지막으로 `tb_net_state`에 기록한 온라인 여부**를 기억한다.
     *
     * 레거시 `ClsQuartzJobNetCheck._lastStatusCache`(키 = `IP_레인번호`)에 대응한다. 상태 패킷은
     * 초 단위로 계속 들어오므로, 이 캐시 없이 매 패킷마다 갱신하면 값이 그대로인 UPDATE가
     * 디바이스 수 × 폴링 주기만큼 DB로 쏟아진다. **상태가 바뀔 때만** 쓰기 위한 필터다.
     */
    private val lastNetState = ConcurrentHashMap<Int, Boolean>()

    fun laneSnapshot(): Set<Int> = laneNumbers.toSet()

    /**
     * [lane]의 온라인 여부가 마지막 기록과 다르면 캐시를 [online]으로 갱신하고 `true`를 반환한다
     * (= DB 쓰기가 필요하다). 같으면 캐시를 건드리지 않고 `false`.
     *
     * 캐시는 "쓰기를 큐에 넣은 시점"에 낙관적으로 갱신되므로, 쓰기가 최종 실패하면 반드시
     * [forgetNetState]로 되돌려야 다음 패킷에서 재시도된다.
     */
    fun markNetStateIfChanged(lane: Int, online: Boolean): Boolean {
        val previous = lastNetState.put(lane, online)
        return previous != online
    }

    /** DB 쓰기 최종 실패 시 호출 — 낙관적으로 갱신했던 캐시를 지워 다음 패킷에서 재시도되게 한다. */
    fun forgetNetState(lane: Int) {
        lastNetState.remove(lane)
    }

    /** `0x4D` 상태 패킷 수신 시 호출 — 레인 집합을 authoritative하게 교체한다. */
    fun replaceLaneNumbers(lanes: Collection<Int>) {
        laneNumbers.clear()
        laneNumbers.addAll(lanes)
        // 더 이상 이 소켓이 싣지 않는 레인의 캐시는 버린다 — 남겨 두면 나중에 같은 레인이
        // 다시 나타났을 때 stale 값과 비교해 필요한 쓰기를 건너뛸 수 있다.
        lastNetState.keys.retainAll(laneNumbers)
        hasAuthoritativeLaneInfo = true
    }

    /** `0x4D` 이외의 패킷에서 레인 번호를 알게 됐을 때 호출 — 축소 없이 추가만 한다. */
    fun ensureLaneKnown(lane: Int) {
        laneNumbers.add(lane)
    }

    fun ownsLane(lane: Int): Boolean = laneNumbers.contains(lane)
}
