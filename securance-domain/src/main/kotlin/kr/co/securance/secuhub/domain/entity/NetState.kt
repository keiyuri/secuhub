package kr.co.securance.secuhub.domain.entity

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.io.Serializable
import java.time.LocalDateTime

/** `tb_net_state`의 복합키 `(dtl_ip, dtl_lane_no, loc_id, grp_id)`. */
@Embeddable
data class NetStateId(
    @Column(name = "dtl_ip", length = 20)
    val dtlIp: String = "",

    @Column(name = "dtl_lane_no")
    val dtlLaneNo: Int = 0,

    @Column(name = "loc_id")
    val locId: Long = 0,

    @Column(name = "grp_id")
    val grpId: Long = 0,
) : Serializable

/**
 * `tb_net_state` — 게이트(레인)별 현재 연결 상태. `usp_net_check_data`/`NetCheckJob`이 갱신한다.
 * `dtlState`가 "Y"면 온라인, "N"이면 오프라인(계획서 3.7절 NetCheckJob 참고).
 */
@Entity
@Table(name = "tb_net_state")
class NetState(
    @EmbeddedId
    val id: NetStateId,

    @Column(name = "dtl_state", nullable = false, length = 1)
    var dtlState: String = "N",

    /** `tb_gate_dtl.dtl_id` — 조회 시점에 IP+레인으로 찾은 게이트 상세의 대리키. */
    @Column(name = "dtl_id")
    var dtlId: Long? = null,

    /** `tb_gate_dtl.dtl_type` 스냅샷(1=Speed,2=Flap,3=Turn,4=Fast). */
    @Column(name = "dtl_type")
    var dtlType: Int? = null,

    /** `tb_gate_dtl.dtl_no`(시리얼 연결 번호) 스냅샷. */
    @Column(name = "dtl_no")
    var dtlNo: Int? = null,

    /**
     * `dtl_state`가 "N"일 때의 ping 결과. 레거시 `ClsQuartzJobNetCheck`는 소켓 생존확인과
     * 별개로 ICMP ping을 떠서 이 값을 채웠으나, 1차 스캐폴드의 [kr.co.securance.secuhub.server.tcp.GateTcpServer]/
     * `NetCheckJob`은 TCP 채널 생존여부만 보고 별도 ping을 수행하지 않는다 — 항상 null.
     * TODO(후속 작업): ping 체크가 필요하면 여기에 채울 것.
     */
    @Column(name = "dtl_ping", length = 1)
    var dtlPing: String? = null,

    @Column(name = "server_ip", length = 20)
    var serverIp: String? = null,

    /**
     * 이 상태를 보고한 백엔드 인스턴스의 논리적 코드. 여러 서버 인스턴스가 분산 배치되는
     * 클러스터 구성을 전제로 한 필드로 보이나, 1차 스캐폴드는 단일 인스턴스 전제라 값을
     * 채울 근거(설정 키)가 없다 — TODO(의도 확인): 클러스터 배치 시 인스턴스 식별자로 채울 것.
     */
    @Column(name = "server_cd", length = 20)
    var serverCd: String? = null,

    @Column(name = "check_time", length = 20)
    var checkTime: String? = null,

    @Column(name = "reg_date", insertable = false, updatable = false)
    val regDate: LocalDateTime? = null,

    @Column(name = "mod_date", insertable = false, updatable = false)
    val modDate: LocalDateTime? = null,
) {
    val isOnline: Boolean
        get() = dtlState == "Y"
}
