package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.web.security.AccessScopeProvider
import jakarta.servlet.http.HttpServletResponse
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root
import kr.co.securance.secuhub.common.util.IpMaskingUtil
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.web.common.DisplayFormat
import kr.co.securance.secuhub.web.common.ExcelExportService
import kr.co.securance.secuhub.web.dashboard.DashboardService
import kr.co.securance.secuhub.web.dashboard.FaultType
import kr.co.securance.secuhub.web.dashboard.alarmText
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.common.gateIpMatches
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.ui.ExtendedModelMap
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * #9 SR_F_ViewEvent — 이벤트/오류 이력 조회(레거시 9종 필터: 위치/그룹/게이트IP/이벤트유형/해결여부/
 * 기간 등). 필터 조합이 화면마다 달라 `@Query` 메서드 나열 대신 [Specification]으로 동적 조립한다.
 */
data class EventSearchFilter(
    val locId: Long? = null,
    val grpId: Long? = null,
    val dtlIp: String? = null,
    val analType: String? = null,
    val resolveYn: String? = null,
    val fromDate: LocalDate,
    val toDate: LocalDate,
    /** 정상 상태 행을 빼고 대시보드의 "미해결 장애"와 같은 기준의 행만 본다. */
    val faultOnly: Boolean = false,
) {
    /**
     * 장애는 전체에 비해 매우 적어, `anal_id`로만 정렬하면 DB가 기본 키를 끝까지 거꾸로 훑을 수 있다.
     * 날짜를 앞에 두면 조회 기간 안에서 끝난다.
     */
    val sort: Sort
        get() = if (faultOnly) Sort.by(Sort.Direction.DESC, "analDate", "analId") else Sort.by(Sort.Direction.DESC, "analId")

    fun toSpecification(): Specification<DataReceiveAnalysis> = Specification { root, query, cb ->
        val predicates = buildList {
            add(cb.greaterThanOrEqualTo(root.get("analDate"), "${fromDate.format(DAY)}0000"))
            add(cb.lessThanOrEqualTo(root.get("analDate"), "${toDate.format(DAY)}2359"))
            // 장애만 볼 때는 지도 마커와 건수가 맞도록 faultPredicates에서 게이트의 현재 소속으로 고른다.
            if (!faultOnly) {
                locId?.let { add(cb.equal(root.get<Long>("locId"), it)) }
                grpId?.let { add(cb.equal(root.get<Long>("grpId"), it)) }
            }
            if (!dtlIp.isNullOrBlank()) add(cb.gateIpMatches(root, dtlIp))
            // 버그 수정(2026-08-14): "유형"(NOR/EVT/PLM/STA) 필터는 파티션 키 컬럼 anal_tp를 봐야
            // 한다 — 이름이 비슷한 anal_type은 레거시가 항상 'B'만 채우는 무관한 컬럼이라, 이 조건을
            // analType으로 걸면 필터를 하나라도 선택하는 순간 결과가 항상 0건이었다
            // (DashboardPushService와 동일한 근본 원인, docs/작업일지.md 0030 참고).
            if (!analType.isNullOrBlank()) add(cb.equal(root.get<String>("analTp"), analType))
            if (!resolveYn.isNullOrBlank()) add(cb.equal(root.get<String>("resolveYn"), resolveYn))
            if (faultOnly) addAll(faultPredicates(root, query, cb))
        }
        cb.and(*predicates.toTypedArray())
    }

    /** `DataReceiveAnalysisRepository.findOpenFaults`의 장애·사용 장치 조건과 같아야 건수가 맞는다. */
    private fun faultPredicates(root: Root<DataReceiveAnalysis>, query: CriteriaQuery<*>, cb: CriteriaBuilder): List<Predicate> {
        val active = query.subquery(Long::class.javaObjectType)
        val gate = active.from(GateDetail::class.java)
        val group = gate.get<GateGroup>("group")
        val location = gate.get<GateLocation>("location")
        val conditions = listOfNotNull(
            cb.equal(gate.get<String>("dtlIp"), root.get<String>("dtlIp")),
            cb.equal(gate.get<Int>("dtlLaneNo"), root.get<Int>("dtlLaneNo")),
            cb.isTrue(gate.get("useYn")),
            cb.isTrue(group.get("useYn")),
            cb.isTrue(location.get("useYn")),
            locId?.let { cb.equal(location.get<Long>("locId"), it) },
            grpId?.let { cb.equal(group.get<Long>("grpId"), it) },
        )
        active.select(gate.get("dtlId")).where(*conditions.toTypedArray())
        return listOf(
            cb.equal(root.get<Int>("errType"), 3),
            cb.or(
                cb.equal(root.get<String>("analDataObjectCode"), "4E"),
                cb.isTrue(root.get("hasErrorEvent")),
            ),
            cb.exists(active),
        )
    }

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
    }
}

@Service
class EventReportService(private val analysisRepository: DataReceiveAnalysisRepository, private val scopeProvider: AccessScopeProvider) {
    fun search(filter: EventSearchFilter, page: Int, size: Int) =
        analysisRepository.findAll(
            filter.toSpecification().and(scopeProvider.laneSpecification()),
            PageRequest.of(page.coerceAtLeast(0), size, filter.sort),
        )

    /** 엑셀 내보내기 — 화면에 보이는 페이지가 아니라 조건에 맞는 전체를 내보내되, 무제한 메모리
     * 사용을 막기 위해 상한을 둔다(초과분은 기간을 좁혀 재조회하도록 안내). */
    fun searchForExport(filter: EventSearchFilter): Page<DataReceiveAnalysis> =
        analysisRepository.findAll(
            filter.toSpecification().and(scopeProvider.laneSpecification()),
            PageRequest.of(0, MAX_EXPORT_ROWS, filter.sort),
        )

    companion object {
        const val MAX_EXPORT_ROWS = 10_000
    }
}

@Controller
@RequestMapping("/reports/events")
class EventReportController(
    private val eventReportService: EventReportService,
    private val locationService: GateLocationService,
    private val groupService: GateGroupService,
    private val excelExportService: ExcelExportService,
    private val menuProvider: MenuProvider,
) {
    @GetMapping
    fun search(
        @RequestParam(required = false) locId: Long?,
        @RequestParam(required = false) grpId: Long?,
        @RequestParam(required = false) dtlIp: String?,
        @RequestParam(required = false) analType: String?,
        @RequestParam(required = false) resolveYn: String?,
        @RequestParam(defaultValue = "false") faultOnly: Boolean,
        @RequestParam(required = false) fromDate: String?,
        @RequestParam(required = false) toDate: String?,
        @RequestParam(defaultValue = "0") page: Int,
        model: Model,
    ): String {
        val filter = toFilter(locId, grpId, dtlIp, analType, resolveYn, faultOnly, fromDate, toDate, model)
        populateCommon(model, filter, locId)
        val result = eventReportService.search(filter, page, PAGE_SIZE)
        model.addAttribute("result", result)
        model.addAttribute("alarmTexts", result.content.associate { it.analId to alarmText(it) })
        model.addAttribute("faultTexts", result.content.associate { it.analId to faultText(it) })
        model.addAttribute("resolveTexts", result.content.associate { it.analId to resolveText(it) })
        return "reports/events"
    }

    @GetMapping("/excel")
    fun exportExcel(
        @RequestParam(required = false) locId: Long?,
        @RequestParam(required = false) grpId: Long?,
        @RequestParam(required = false) dtlIp: String?,
        @RequestParam(required = false) analType: String?,
        @RequestParam(required = false) resolveYn: String?,
        @RequestParam(defaultValue = "false") faultOnly: Boolean,
        @RequestParam(required = false) fromDate: String?,
        @RequestParam(required = false) toDate: String?,
        response: HttpServletResponse,
    ) {
        // 엑셀 다운로드 응답에는 안내 메시지를 실을 화면이 없다(LogReportController.exportExcel과
        // 동일한 이유로 Model을 요구하지 않는 대신 빈 Model을 넘긴다).
        val filter = toFilter(locId, grpId, dtlIp, analType, resolveYn, faultOnly, fromDate, toDate, ExtendedModelMap())
        val page = eventReportService.searchForExport(filter)
        // 상한을 넘는데 내려주면 잘린 파일이 완전한 결과로 보인다.
        if (page.totalElements > EventReportService.MAX_EXPORT_ROWS) {
            response.sendError(
                HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                "조회 결과가 ${DisplayFormat.count(EventReportService.MAX_EXPORT_ROWS)}건을 초과합니다(총 ${DisplayFormat.count(page.totalElements)}건). 조회 기간을 좁혀 다시 시도하세요.",
            )
            return
        }
        val rows = page.content
        excelExportService.export(
            response = response,
            fileName = "이벤트이력",
            headers = listOf("발생일시", "유형", "IP", "레인", "화재·비상", "메인모터", "서브모터", "해결여부", "해결자", "해결일시", "장애내용"),
            rows = rows.map {
                listOf(
                    // "유형" 컬럼도 같은 이유로 anal_tp를 내보낸다(analType은 항상 'B').
                    DisplayFormat.dateTime(it.analDate), DisplayFormat.analType(it.analTp), IpMaskingUtil.display(it.dtlIp), it.dtlLaneNo,
                    alarmText(it), it.descMainMotorError, it.descSlaveMotorError,
                    // 미해결 화재·비상 행의 처리자·시각은 비어 있거나 "신호가 꺼진 시각"이라 해결로 보이면 안 된다.
                    // 해결할 것이 없는 행의 "-"는 수식 방지 규칙에 걸려 "'-"가 되므로 빈 칸으로 둔다.
                    resolveText(it).takeUnless { text -> text == "-" }, it.resolveUser.takeIf { _ -> it.resolveYn == "Y" },
                    DisplayFormat.dateTime(it.resolveDate?.takeIf { _ -> it.resolveYn == "Y" }), faultText(it),
                )
            },
        )
    }

    /** 화재·비상·모터 열에 나오지 않는 센서·통신·전원 장애도 무엇인지 알 수 있게 한다. 장애가 아니면 비운다. */
    private fun faultText(row: DataReceiveAnalysis): String = if (FaultType.isFault(row)) FaultType.describe(row) else ""

    private fun resolveText(row: DataReceiveAnalysis): String = DisplayFormat.resolved(row.resolveYn, FaultType.isFault(row) || FaultType.isAlarm(row))

    private fun toFilter(
        locId: Long?, grpId: Long?, dtlIp: String?, analType: String?, resolveYn: String?, faultOnly: Boolean,
        fromDate: String?, toDate: String?, model: Model,
    ): EventSearchFilter {
        val to = toDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        // 장애만 볼 때의 기본 기간은 대시보드와 같아야 링크를 눌렀을 때 건수가 맞는다.
        val defaultDays = if (faultOnly) DashboardService.PERIOD_DAYS else 6L
        var from = fromDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: to.minusDays(defaultDays)

        // 다른 리포트(LogReportController/AccessReportController)와 동일하게 조회기간 상한을 둔다
        // (코드 리뷰 지적, 2026-08-28) — 이 화면만 상한이 없어 넓은 기간을 반복 조회하면 매 요청마다
        // 넓은 analDate 범위 스캔이 발생해 DB 부하가 커질 수 있었다.
        if (from.isBefore(to.minusMonths(3))) {
            model.addAttribute("error", "최근 3개월까지만 조회 가능합니다.")
            from = to.minusMonths(3)
        }
        return EventSearchFilter(locId, grpId, dtlIp, analType, resolveYn, from, to, faultOnly)
    }

    private fun populateCommon(model: Model, filter: EventSearchFilter, locId: Long?) {
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "이벤트 이력 조회")
        model.addAttribute("allLocations", locationService.findAllActive())
        model.addAttribute("allGroups", groupService.findAllActiveByLocation(locId))
        model.addAttribute("filter", filter)
        model.addAttribute("selectedLocId", filter.locId)
        model.addAttribute("selectedGrpId", filter.grpId)
        model.addAttribute("dtlIp", filter.dtlIp)
        model.addAttribute("analType", filter.analType)
        model.addAttribute("resolveYn", filter.resolveYn)
        model.addAttribute("faultOnly", filter.faultOnly)
        model.addAttribute("fromDate", filter.fromDate)
        model.addAttribute("toDate", filter.toDate)
    }

    private companion object {
        const val PAGE_SIZE = 30
    }
}
