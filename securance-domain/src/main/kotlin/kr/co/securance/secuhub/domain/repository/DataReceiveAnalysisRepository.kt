package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/**
 * 표시할 장애가 있는 분석 행의 JPQL 조건(별칭 `a`). GateControl의 `AnalFaultPresentCond`와 같은 기준이다.
 *
 * 실장비는 정상 상태에도 `err_type = 3`을 보내므로 장애 설명이 있는 행만 장애로 본다. 전원 장애(오브젝트 코드 `4E`)는
 * `has_error_event` 생성 컬럼에 포함되지 않아 따로 조건을 둔다. 화재·비상은 장애가 아니라 이벤트다([ALARM_PRESENT]).
 */
private const val FAULT_PRESENT = "a.errType = 3 AND (a.analDataObjectCode = '4E' OR a.hasErrorEvent = true)"

/**
 * 화재·비상 경보가 있는 행(운영상 같은 뜻이다). 장애 건수에는 넣지 않지만, 운영자가 해제하기 전까지는
 * 경고창·경보 표시·명령 재확인의 대상이다.
 */
private const val ALARM_PRESENT =
    "a.errType = 3 AND (TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus12) <> '')"

/**
 * 사용 중인 장치의 행만 남긴다. JOIN이 아니라 EXISTS라서 행이 불어나지 않는다.
 *
 * 위치·그룹의 사용을 꺼도 소속 장치의 `use_yn`은 그대로 `Y`다. 게이트 트리와 지도에는 그런 장치가 나오지
 * 않으므로 장애도 세지 않는다([GateDetailRepository.findDashboardLanes]와 같은 기준).
 */
private const val ACTIVE_DEVICE =
    "EXISTS (SELECT d.dtlId FROM GateDetail d JOIN d.group g JOIN d.location l " +
        "WHERE d.dtlIp = a.dtlIp AND d.dtlLaneNo = a.dtlLaneNo " +
        "AND d.useYn = true AND g.useYn = true AND l.useYn = true)"

/** 화면에 이벤트로 보여 줄 표시가 있는 행. 일반 OPEN/CLOSE(05)만 있는 행은 뺀다. */
private const val EVENT_PRESENT =
    "a.hasStatusEvent = true AND (TRIM(a.descGateStatus01) <> '' OR TRIM(a.descGateStatus02) <> '' " +
        "OR TRIM(a.descGateStatus03) <> '' OR TRIM(a.descGateStatus04) <> '' OR TRIM(a.descGateStatus06) <> '' " +
        "OR TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus08) <> '' OR TRIM(a.descGateStatus12) <> '')"

/** 권한 범위 조건. `laneKeys`의 원소는 `dtl_ip/dtl_lane_no`이며 `restricted`가 false면 무시한다. */
private const val IN_SCOPE =
    "(:restricted = false OR CONCAT(a.dtlIp, '/', CAST(a.dtlLaneNo AS string)) IN :laneKeys)"

/** 레인·장애 유형별 건수. [faultType]은 `power`/`motor`/`comm`/`sensor`다. */
interface LaneFaultCount {
    val dtlIp: String
    val dtlLaneNo: Int
    val faultType: String
    val total: Long
    val resolved: Long
}

/** 레인별 이벤트 건수. `cNN`은 `desc_gate_statusNN`에 값이 있는 행 수다. */
interface LaneEventCount {
    val dtlIp: String
    val dtlLaneNo: Int
    val c01: Long
    val c02: Long
    val c03: Long
    val c04: Long
    val c06: Long

    /** 화재(07) 또는 비상(12). 한 행에 둘 다 있어도 1건이다. */
    val c07: Long
    val c08: Long
}

/**
 * `tb_data_rcv_anal` 리포지토리.
 *
 * [findOpenFaults]는 레거시 뷰 `uvw_anlz_error`를 리포지토리 쿼리로 이식한 것이다
 * (계획서 4.4절: DB 뷰 대신 서비스 계층).
 *
 * `resolve*` 계열은 레거시 `ClsMariaDB.UpdateResetFlag`/`UpdateResetFlagSensor`/
 * `UpdateResetFlagMotor`의 이식이다. 레거시는 IP 단위로만 해제했으나(다중 레인 장비에서
 * 한 레인 리셋이 다른 레인 장애까지 해제해 버림) 여기서는 **레인 번호까지 조건에 넣어**
 * 리셋한 레인의 장애만 해제한다.
 */
/**
 * [JpaSpecificationExecutor] 추가 — #9 SR_F_ViewEvent(계획서 4절)가 위치/그룹/게이트/이벤트유형/
 * 해결여부/기간 등 9종 필터를 임의 조합으로 조회해야 해서, 조합마다 `@Query` 메서드를 만드는 대신
 * 동적 조건 조립이 필요하다.
 */
interface DataReceiveAnalysisRepository : JpaRepository<DataReceiveAnalysis, Long>, JpaSpecificationExecutor<DataReceiveAnalysis> {

    /**
     * 그룹별 미해결 장애 수. 대시보드 배너와 어긋나지 않게 같은 기준([FAULT_PRESENT], [ACTIVE_DEVICE])을 쓴다.
     *
     * 행에 남은 그룹이 아니라 게이트의 현재 그룹으로 센다 — 게이트를 옮기면 현재 그룹이 "정상"으로 보인다.
     * `(dtl_ip, dtl_lane_no)`는 장치마다 하나라 JOIN으로 행이 불어나지 않는다.
     */
    @Query(
        """
        SELECT d.group.grpId, COUNT(a) FROM DataReceiveAnalysis a
          JOIN GateDetail d ON d.dtlIp = a.dtlIp AND d.dtlLaneNo = a.dtlLaneNo AND d.useYn = true
         WHERE d.group.grpId IN :grpIds AND a.resolveYn = 'N'
           AND a.analDate >= :fromDate
           AND $FAULT_PRESENT AND $ACTIVE_DEVICE
         GROUP BY d.group.grpId
        """,
    )
    fun countOpenFaultsByGroup(@Param("grpIds") grpIds: Collection<Long>, @Param("fromDate") fromDate: String): List<Array<Any>>

    /** 그룹별 화재·비상 경보 중인 레인 수. 지도·트리의 경보 표시에 쓴다. */
    @Query(
        """
        SELECT d.group.grpId, COUNT(DISTINCT d.dtlId) FROM DataReceiveAnalysis a
          JOIN GateDetail d ON d.dtlIp = a.dtlIp AND d.dtlLaneNo = a.dtlLaneNo AND d.useYn = true
         WHERE d.group.grpId IN :grpIds AND a.resolveYn = 'N'
           AND a.analDate >= :fromDate
           AND $ALARM_PRESENT AND $ACTIVE_DEVICE
         GROUP BY d.group.grpId
        """,
    )
    fun countOpenAlarmsByGroup(@Param("grpIds") grpIds: Collection<Long>, @Param("fromDate") fromDate: String): List<Array<Any>>

    /** 화재·비상 경보 중인 사용 장치 레인. 각 원소는 `[dtl_ip, dtl_lane_no]`다. */
    @Query(
        """
        SELECT DISTINCT a.dtlIp, a.dtlLaneNo FROM DataReceiveAnalysis a
         WHERE a.analDate >= :fromDate AND a.resolveYn = 'N'
           AND $ALARM_PRESENT AND $ACTIVE_DEVICE
        """,
    )
    fun findAlarmLanes(@Param("fromDate") fromDate: String): List<Array<Any>>

    /** 같은 장애의 행을 다시 만들지 않으려고 그 레인의 오늘 미해결 장애를 최신순으로 읽는다. */
    fun findTop20ByDtlIpAndDtlLaneNoAndErrTypeAndResolveYnAndAnalDateStartingWithOrderByAnalIdDesc(
        dtlIp: String,
        dtlLaneNo: Int,
        errType: Int,
        resolveYn: String,
        analDatePrefix: String,
    ): List<DataReceiveAnalysis>

    /**
     * 미해결 장애를 최신순으로 읽는다. 장애는 `anal_tp`가 여러 값일 수 있어 `anal_tp`로 거르지 않는다.
     *
     * `anal_id`만으로 정렬하면 조건에 맞는 행이 적을 때 기본 키를 끝까지 거꾸로 훑을 수 있어,
     * 날짜 인덱스 구간 안에서 끝나도록 `anal_date`를 앞에 둔다([findActivities]도 같다).
     */
    @Query(
        """
        SELECT a FROM DataReceiveAnalysis a
        WHERE a.analDate >= :sinceDate AND a.resolveYn = 'N'
          AND $FAULT_PRESENT AND $ACTIVE_DEVICE AND $IN_SCOPE
        ORDER BY a.analDate DESC, a.analId DESC
        """,
    )
    fun findOpenFaults(
        @Param("sinceDate") sinceDate: String,
        @Param("restricted") restricted: Boolean,
        @Param("laneKeys") laneKeys: Collection<String>,
        pageable: Pageable,
    ): List<DataReceiveAnalysis>

    /**
     * 장애와 이벤트를 섞어 최신순으로 읽는다. 해결된 장애도 포함한다.
     *
     * 사용하지 않는 장치의 장애가 이벤트 조건으로 들어와 "미해결 장애"로 보이지 않게 한다. `NOT (...)`은 설명 컬럼이 NULL이면 결과도 NULL이 되어 정상 이벤트까지 빠지므로 CASE를 쓴다.
     */
    @Query(
        """
        SELECT a FROM DataReceiveAnalysis a
        WHERE a.analDate >= :sinceDate
          AND (($FAULT_PRESENT AND $ACTIVE_DEVICE)
               OR ($EVENT_PRESENT AND CASE WHEN $FAULT_PRESENT THEN 1 ELSE 0 END = 0))
          AND $IN_SCOPE
        ORDER BY a.analDate DESC, a.analId DESC
        """,
    )
    fun findActivities(
        @Param("sinceDate") sinceDate: String,
        @Param("restricted") restricted: Boolean,
        @Param("laneKeys") laneKeys: Collection<String>,
        pageable: Pageable,
    ): List<DataReceiveAnalysis>

    /**
     * 장애 유형별 발생·해결 건수. 한 행에 표시가 여럿이면 위에 적은 유형 하나로만 센다(GateControl과 같은 우선순위).
     * 권한 범위는 부르는 쪽에서 레인으로 거른다 — 사용자 수와 관계없이 한 번만 읽기 위해서다.
     */
    @Query(
        """
        SELECT a.dtlIp AS dtlIp, a.dtlLaneNo AS dtlLaneNo,
               CASE WHEN a.analDataObjectCode = '4E' THEN 'power'
                    WHEN UPPER(a.descGateStatus10) LIKE '%MOTOR%' OR UPPER(a.descGateStatus11) LIKE '%MOTOR%' THEN 'motor'
                    WHEN UPPER(a.descGateStatus09) LIKE '%COMMUNICATION%' THEN 'comm'
                    ELSE 'sensor' END AS faultType,
               COUNT(a) AS total,
               SUM(CASE WHEN a.resolveYn = 'Y' THEN 1 ELSE 0 END) AS resolved
          FROM DataReceiveAnalysis a
         WHERE a.analDate >= :sinceDate AND $FAULT_PRESENT AND $ACTIVE_DEVICE
         GROUP BY dtlIp, dtlLaneNo, faultType
        """,
    )
    fun countFaultsByLane(@Param("sinceDate") sinceDate: String): List<LaneFaultCount>

    /** 이벤트 유형별 건수. 한 행에 표시가 여럿이면 유형마다 센다. */
    @Query(
        """
        SELECT a.dtlIp AS dtlIp, a.dtlLaneNo AS dtlLaneNo,
               SUM(CASE WHEN TRIM(a.descGateStatus01) <> '' THEN 1 ELSE 0 END) AS c01,
               SUM(CASE WHEN TRIM(a.descGateStatus02) <> '' THEN 1 ELSE 0 END) AS c02,
               SUM(CASE WHEN TRIM(a.descGateStatus03) <> '' THEN 1 ELSE 0 END) AS c03,
               SUM(CASE WHEN TRIM(a.descGateStatus04) <> '' THEN 1 ELSE 0 END) AS c04,
               SUM(CASE WHEN TRIM(a.descGateStatus06) <> '' THEN 1 ELSE 0 END) AS c06,
               SUM(CASE WHEN TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus12) <> '' THEN 1 ELSE 0 END) AS c07,
               SUM(CASE WHEN TRIM(a.descGateStatus08) <> '' THEN 1 ELSE 0 END) AS c08
          FROM DataReceiveAnalysis a
         WHERE a.analDate >= :sinceDate AND $EVENT_PRESENT
         GROUP BY a.dtlIp, a.dtlLaneNo
        """,
    )
    fun countEventsByLane(@Param("sinceDate") sinceDate: String): List<LaneEventCount>

    /**
     * 게이트 전체 장애 해제(레거시 `UpdateResetFlag` — 조건 `has_error_event = 1`). 전원 장애(`4E`)는 생성
     * 컬럼에 들어가지 않아 따로 더한다. 화재만 있는 행은 리셋으로 풀지 않는다(장비가 신호를 내려야 한다).
     * 생성 컬럼을 그대로 조건에 써서 인덱스를 탄다(문서 정정, 2026-09-01 DB 점검 — 원래 이름
     * `IDX_ANAL_ERR3_SCAN(err_type, has_error_event, anal_id)`은 [V2__fix_dashboard_query_indexes.sql]이
     * `idx_anal_err3_tp_date(err_type, has_error_event, resolve_yn, anal_tp, anal_date)`로 대체한 뒤로
     * 개발 DB에 더 이상 존재하지 않는다 — 옵티마이저는 이름이 아니라 조건으로 인덱스를 고르므로
     * 동작에는 영향 없다).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE DataReceiveAnalysis a
           SET a.resolveYn = 'Y', a.resolveDate = :resolvedAt, a.resolveUser = :resolvedBy
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND (a.hasErrorEvent = true OR a.analDataObjectCode = '4E')
           AND COALESCE(TRIM(a.descGateStatus07), '') = '' AND COALESCE(TRIM(a.descGateStatus12), '') = ''
           AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo
           AND a.analDate >= :fromDate AND a.analDate <= :toDate
        """,
    )
    fun resolveAllErrors(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
        @Param("toDate") toDate: String,
        @Param("resolvedBy") resolvedBy: String,
        @Param("resolvedAt") resolvedAt: LocalDateTime,
    ): Int

    /**
     * 운영/안전 센서 장애 해제(레거시 `UpdateResetFlagSensor` — 13개 desc 컬럼 중 하나라도 값이 있으면 대상).
     *
     * 레거시는 `LENGTH(TRIM(CONCAT(...)))`로 판정하면서 NULL 컬럼 하나가 CONCAT 전체를 NULL로
     * 만들어 실제 장애가 있어도 누락되는 버그가 있었다(2026-07-22 `IFNULL` 추가로 수정).
     * 여기서는 조건이 컬럼별 OR이라 그 문제가 발생하지 않는다. 화재·비상이 없는지 보는 조건만은 NULL에서
     * 거짓이 되므로(단독 스키마는 NULL 허용) `COALESCE`로 감싼다. 이 파일의 다른 해제 쿼리도 같다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE DataReceiveAnalysis a
           SET a.resolveYn = 'Y', a.resolveDate = :resolvedAt, a.resolveUser = :resolvedBy
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo
           AND a.analDate >= :fromDate AND a.analDate <= :toDate
           AND (TRIM(a.descOperation01) <> '' OR TRIM(a.descOperation02) <> ''
             OR TRIM(a.descOperation03) <> '' OR TRIM(a.descOperation04) <> ''
             OR TRIM(a.descSafety01) <> '' OR TRIM(a.descSafety02) <> ''
             OR TRIM(a.descSafety03) <> '' OR TRIM(a.descSafety04) <> ''
             OR TRIM(a.descOperation05) <> '' OR TRIM(a.descOperation06) <> ''
             OR TRIM(a.descOperation07) <> '' OR TRIM(a.descOperation08) <> ''
             OR TRIM(a.descGateStatus09) <> '')
           AND COALESCE(TRIM(a.descGateStatus07), '') = '' AND COALESCE(TRIM(a.descGateStatus12), '') = ''
        """,
    )
    fun resolveSensorErrors(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
        @Param("toDate") toDate: String,
        @Param("resolvedBy") resolvedBy: String,
        @Param("resolvedAt") resolvedAt: LocalDateTime,
    ): Int

    /** 모터 장애 해제(레거시 `UpdateResetFlagMotor` — `desc_gate_status10`/`11`). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE DataReceiveAnalysis a
           SET a.resolveYn = 'Y', a.resolveDate = :resolvedAt, a.resolveUser = :resolvedBy
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo
           AND a.analDate >= :fromDate AND a.analDate <= :toDate
           AND (TRIM(a.descGateStatus10) <> '' OR TRIM(a.descGateStatus11) <> '')
           AND COALESCE(TRIM(a.descGateStatus07), '') = '' AND COALESCE(TRIM(a.descGateStatus12), '') = ''
        """,
    )
    fun resolveMotorErrors(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
        @Param("toDate") toDate: String,
        @Param("resolvedBy") resolvedBy: String,
        @Param("resolvedAt") resolvedAt: LocalDateTime,
    ): Int

    /** 전원 장애 해제(오브젝트 코드 `4E`). 레거시에는 대응하는 해제가 없어 행이 계속 남았다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE DataReceiveAnalysis a
           SET a.resolveYn = 'Y', a.resolveDate = :resolvedAt, a.resolveUser = :resolvedBy
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo
           AND a.analDate >= :fromDate AND a.analDate <= :toDate
           AND a.analDataObjectCode = '4E'
           AND COALESCE(TRIM(a.descGateStatus07), '') = '' AND COALESCE(TRIM(a.descGateStatus12), '') = ''
        """,
    )
    fun resolvePowerErrors(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
        @Param("toDate") toDate: String,
        @Param("resolvedBy") resolvedBy: String,
        @Param("resolvedAt") resolvedAt: LocalDateTime,
    ): Int

    /** 해제되지 않은 화재·비상이 있는 레인. 각 원소는 `[dtl_ip, dtl_lane_no]`다. */
    @Query(
        """
        SELECT DISTINCT a.dtlIp, a.dtlLaneNo FROM DataReceiveAnalysis a
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND a.analDate >= :fromDate
           AND (TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus12) <> '')
        """,
    )
    fun findBurningLanes(@Param("fromDate") fromDate: String): List<Array<Any>>

    // ── 화재(07)·비상(12) — 자동으로 해제하지 않는다. 미해결 행의 `resolve_date`는 신호가 꺼진 시각,
    //    `resolve_user`는 해제할 때만 적는다(리셋으로는 풀리지 않는다).

    /** GateControl 스키마에만 있는 `fire_close_yn`(경고 창에서 확인) 열이 이 DB에 있는지. */
    @Query(
        value = """
        SELECT COUNT(*) FROM information_schema.columns
         WHERE table_schema = SCHEMA()
           AND LOWER(table_name) = 'tb_data_rcv_anal' AND LOWER(column_name) = 'fire_close_yn'
        """,
        nativeQuery = true,
    )
    fun countFireCloseColumn(): Long

    /** [countFireCloseColumn]이 1인 DB에서만 부른다. 파티션 키(`anal_date`)를 함께 건다. */
    @Query(
        value = "SELECT fire_close_yn FROM tb_data_rcv_anal WHERE anal_id = :analId AND anal_date = :analDate",
        nativeQuery = true,
    )
    fun findFireCloseYn(@Param("analId") analId: Long, @Param("analDate") analDate: String): String?

    /** [countFireCloseColumn]이 1인 DB에서만 부른다. 경고 창에서 확인하지 않은 화재·비상 행으로, 해제하면 안 된다. */
    @Query(
        value = """
        SELECT anal_id FROM tb_data_rcv_anal
         WHERE err_type = 3 AND resolve_yn = 'N' AND dtl_ip = :dtlIp AND dtl_lane_no = :dtlLaneNo AND anal_date >= :fromDate
           AND (TRIM(desc_gate_status07) <> '' OR TRIM(desc_gate_status12) <> '')
           AND COALESCE(fire_close_yn, 'N') <> 'Y'
        """,
        nativeQuery = true,
    )
    fun findUnconfirmedAlarmIds(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
    ): List<Long>

    /** 그 레인에 남은 미해결 화재·비상 행 수. 해제 뒤에 남은 것을 알리는 데 쓴다. */
    @Query(
        """
        SELECT COUNT(a) FROM DataReceiveAnalysis a
         WHERE a.errType = 3 AND a.resolveYn = 'N' AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo
           AND (TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus12) <> '')
        """,
    )
    fun countOpenFireEmergency(@Param("dtlIp") dtlIp: String, @Param("dtlLaneNo") dtlLaneNo: Int): Long

    /**
     * 운영자의 화재·비상 해제: 신호가 이미 꺼진 행과, `staleBefore`보다 오래된 행을 해결한다. 리셋은 화재·비상을 풀지 않는다.
     *
     * 오래된 행은 더 갱신되지 않아 종료 시각이 영영 적히지 않으므로 종료를 요구하지 않는다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE DataReceiveAnalysis a
           SET a.resolveYn = 'Y', a.resolveDate = :at, a.resolveUser = :resolvedBy
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo AND a.analDate >= :fromDate
           AND (TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus12) <> '')
           AND (a.resolveDate IS NOT NULL OR a.analDate < :staleBefore)
           AND a.analId NOT IN :keepIds
        """,
    )
    fun clearEndedFireEmergency(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
        @Param("resolvedBy") resolvedBy: String,
        @Param("at") at: LocalDateTime,
        @Param("keepIds") keepIds: Collection<Long>,
        @Param("staleBefore") staleBefore: String,
    ): Int

    /**
     * 신호가 꺼진 시각만 적고 미해결로 둔다. 같은 신호가 다시 켜지면 새 행을 만들어 다시 경보한다.
     *
     * 화재가 있는 행은 화재가, 다른 장애와 겹친 비상 행은 그 장애까지 꺼져야(`normal`) 종료로 본다.
     * 비상만 깜박일 때마다 새 행이 생기지 않게 한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE DataReceiveAnalysis a
           SET a.resolveDate = :at
         WHERE a.errType = 3 AND a.resolveYn = 'N'
           AND a.dtlIp = :dtlIp AND a.dtlLaneNo = :dtlLaneNo AND a.analDate >= :fromDate
           AND (TRIM(a.descGateStatus07) <> '' OR TRIM(a.descGateStatus12) <> '')
           AND a.resolveDate IS NULL
           AND (COALESCE(TRIM(a.descGateStatus07), '') = '' OR :fireOff = TRUE)
           AND (COALESCE(TRIM(a.descGateStatus12), '') = '' OR :emergencyOff = TRUE)
           AND (TRIM(a.descGateStatus07) <> '' OR a.hasErrorEvent = FALSE OR :normal = TRUE)
        """,
    )
    fun markFireEmergencyEnded(
        @Param("dtlIp") dtlIp: String,
        @Param("dtlLaneNo") dtlLaneNo: Int,
        @Param("fromDate") fromDate: String,
        @Param("fireOff") fireOff: Boolean,
        @Param("emergencyOff") emergencyOff: Boolean,
        @Param("normal") normal: Boolean,
        @Param("at") at: LocalDateTime,
    ): Int

    /**
     * D5 데이터 보관 정책(2026-08-12) — `anal_date`(`yyyyMMddHHmm`) 기준 컷오프보다 오래된 분석
     * 결과를 배치 단위로 삭제한다. [DataReceiveRepository.deleteBatchOlderThan]과 동일한 이유로
     * 네이티브 `LIMIT` 삭제를 쓴다.
     *
     * `@Transactional` 필요 이유도 동일 KDoc 참고(Codex 적대적 리뷰 지적, 2026-08-20, [high]).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "DELETE FROM tb_data_rcv_anal WHERE anal_date < :cutoff LIMIT :batchSize", nativeQuery = true)
    fun deleteBatchOlderThan(@Param("cutoff") cutoff: String, @Param("batchSize") batchSize: Int): Int

    /**
     * 레인 1개의 "당일 전체 상태 데이터 upsert"(2026-08-14) — [GatePacketPersister.persistStatusAnalysis]가
     * 매 상태 패킷마다 이 레인의 최신 행을 조회해, 오늘 날짜의 동일 데이터면 `rcv_date`만 갱신하고
     * 아니면 새 행을 INSERT한다. `IDX_ANAL_LANE_LATEST(dtl_ip, dtl_lane_no, anal_id)`([V25__add_anal_lane_latest_index.sql])
     * 로 정렬까지 인덱스로 커버한다.
     */
    fun findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(dtlIp: String, dtlLaneNo: Int): DataReceiveAnalysis?

    /**
     * `DashboardPushService.pushNewAlerts`가 3초마다 폴링하는 "새로 생긴 미해결 오류" 조회.
     *
     * 버그 수정(2026-08-14): 기존에는 이 조건을 웹 계층의 `Specification`으로 즉석 조립하면서
     * 파티션 키인 `anal_tp`(NOR/EVT/PLM/STA) 대신 이름이 비슷한 `anal_type`(레거시 트리거가 항상
     * `'B'`만 넣는, 전혀 다른 의미의 컬럼)을 잘못 참조했다. 그 결과 `anal_type IN ('PLM','STA')`가
     * 전체 686,848행 중 단 한 건도 매치하지 못해 (1) 실시간 장애/화재 팝업(#1/#17)이 한 번도 뜨지
     * 않았고, (2) `initializeBaseline()`도 동일한 이유로 항상 빈 결과 → `lastSeenAnalId`가 0에
     * 영원히 고정돼, 매 폴링마다 `anal_id > 0` 조건으로 미해결 오류(err_type=3 AND
     * has_error_event AND resolve_yn='N') 전체(스냅샷 시점 327,804행 추정)를 다시 스캔하고
     * 있었다. 이 무의미한 전체 스캔이 3초마다 반복되며 테이블이 계속 자라 결국 `20260814-01.txt`의
     * `SocketTimeoutException`(Hikari 커넥션 강제 종료 및 후속 롤백 실패까지 연쇄)으로 이어졌다.
     *
     * 올바른 컬럼(`anal_tp`)으로 고치면 정상 동작 시 `anal_id > baseline` 범위가 "직전 폴링 이후
     * 새로 생긴 몇 건"으로 좁혀져, 기존 인덱스만으로도 충분히 빠르다(문서 정정, 2026-09-01 DB
     * 점검 — 원래 이름 `IDX_ANAL_ERR3_SCAN(err_type, has_error_event, anal_id)`은
     * [V2__fix_dashboard_query_indexes.sql]이 대체한 뒤로 존재하지 않고, `anal_id` 범위 조건은
     * 실제로는 PRIMARY 인덱스 range 스캔으로 처리된다 — 개발 DB에서 실제 최신 anal_id 근방
     * 임계값으로 EXPLAIN 시 rows 수십 건 수준, ANALYZE 실측도 수 ms대로 확인됨). 별도 인덱스
     * 추가는 불필요했다. 장기간 다운타임 이후 재기동 시 밀린 오류가 한꺼번에 몰리는 상황을 대비해 `limit`로
     * 상한을 둔다(한 번에 못 따라잡은 나머지는 baseline이 그 배치의 최대값으로 전진하므로 다음
     * 폴링에서 이어서 처리된다).
     */
    @Query(
        """
        SELECT a FROM DataReceiveAnalysis a
        WHERE a.analId > :sinceExclusive
          AND (($FAULT_PRESENT) OR ($ALARM_PRESENT)) AND $ACTIVE_DEVICE
          AND a.resolveYn = 'N'
        ORDER BY a.analId ASC
        """,
    )
    fun findNewUnresolvedErrors(@Param("sinceExclusive") sinceExclusive: Long, limit: Pageable): List<DataReceiveAnalysis>

    /**
     * 앱 기동 시 `lastSeenAnalId` 기준선을 잡는 데 쓰는 최신 anal_id. 2026-12-24부터 유형과 관계없이
     * 테이블 전체에서 구한다 — 화재(EVT)까지 포함해야 하고, 조건을 붙이면 인덱스를 타지 못한다.
     *
     * 버그 수정(2026-08-14, `/codex:adversarial-review` [high] 지적): 이전에는 [findNewUnresolvedErrors]와
     * 동일하게 `resolve_yn = 'N'` 조건을 걸었다 — 운영 DB처럼 오류 대부분이 이미 해결 처리된
     * 환경에서는 미해결 행의 MAX(anal_id)가 실제 최신 anal_id보다 훨씬 뒤처지거나(오래전에 해결
     * 안 된 행 하나만 남아있는 경우), 미해결 행이 아예 없으면 0으로 잡힌다. 그러면 기동 직후
     * `lastSeenAnalId`가 과거(또는 0)에 고정되고, 이후 매 폴링마다 [findNewUnresolvedErrors]가
     * 그 오래된 지점부터 현재까지 전체 구간을 다시 스캔해야 한다 — `resolve_yn` 조건이 없어도
     * 범위 자체가 크면 느려져, 이번 수정이 없애려던 소켓 타임아웃이 그대로 재현될 수 있었다.
     *
     * 그래서 기준선은 해결 여부와 무관하게 "PLM/STA 스트림에 실제로 마지막까지 쌓인 지점"으로
     * 잡아야 한다 — 그래야 기동 직후 첫 폴링부터 [findNewUnresolvedErrors]의 `anal_id > baseline`
     * 범위가 항상 좁게 유지된다(문서 정정, 2026-09-01 DB 점검 — 원래 이름 `IDX_ANAL_ERR3_SCAN`은
     * [V2__fix_dashboard_query_indexes.sql]이 대체한 뒤로 존재하지 않음. 이 쿼리는
     * `idx_anal_err3_tp_date`를 `ref` 접근으로 타 개발 DB에서 실측 수 ms대로 확인됨).
     */
    @Query(
        """
        SELECT MAX(a.analId) FROM DataReceiveAnalysis a
        """,
    )
    fun findMaxErrorAnalId(): Long?
}
