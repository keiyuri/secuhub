package kr.co.securance.secuhub.domain.entity

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import kr.co.securance.secuhub.domain.converter.YnConverter

/**
 * `tb_gate_dtl` — 게이트(레인) 상세. 실제 하드웨어 커넥션의 대상이 되는 최소 단위.
 *
 * 자연키 `(dtlIp, dtlLaneNo)`가 레거시 뷰 전반에서 실제 조인 키로 쓰이므로(계획서 4.2절)
 * 대리키(dtlId)와 별개로 유니크 제약을 유지한다.
 */
@Entity
@Table(
    name = "tb_gate_dtl",
    uniqueConstraints = [UniqueConstraint(name = "uq_gate_dtl_ip_lane", columnNames = ["dtl_ip", "dtl_lane_no"])],
)
class GateDetail(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "dtl_id")
    val dtlId: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "loc_id", nullable = false)
    var location: GateLocation,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "grp_id", nullable = false)
    var group: GateGroup,

    @Column(name = "dtl_ip", nullable = false, length = 20)
    var dtlIp: String,

    @Column(name = "dtl_lane_no", nullable = false)
    var dtlLaneNo: Int,

    /** 게이트 타입 원시값(1=Speed,2=Flap,3=Turn,4=Fast) — [kr.co.securance.secuhub.common.gate.GateTypeCodes] 참고. */
    @Column(name = "dtl_type", nullable = false)
    var dtlType: Int,

    /** 1=Net/Wifi, 4=BLE. */
    @Column(name = "connect_type", nullable = false)
    var connectType: Int = 1,

    /** 시리얼 연결 번호 — `dtl_lane_no`(레인 번호)와 별개 축이다. 레거시 뷰 전반의 조인 키로 쓰인다. */
    @Column(name = "dtl_no")
    var dtlNo: Int? = null,

    @Column(name = "dtl_nm", length = 200)
    var dtlName: String? = null,

    @Convert(converter = YnConverter::class)
    @Column(name = "use_yn", nullable = false)
    var useYn: Boolean = true,

    /** 분석/제어 대상 여부 — false면 SendControlJob/NetCheckJob 등이 이 레인을 건너뛴다. */
    @Convert(converter = YnConverter::class)
    @Column(name = "analysis_yn", nullable = false)
    var analysisYn: Boolean = true,
)
