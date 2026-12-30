package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.security.AccessScopeProvider
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import kr.co.securance.secuhub.domain.entity.CodeMaster
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.CodeMasterRepository
import kr.co.securance.secuhub.domain.repository.GateGroupRepository
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.mvc.support.RedirectAttributes

/** `tb_code`(코드그룹 `GATE_TYPE`)을 게이트 타입 선택 콤보용으로 조회한다(계획서 4.3절). */
@Service
class GateTypeCodeService(private val codeMasterRepository: CodeMasterRepository) {
    fun gateTypes(): List<CodeMaster> = codeMasterRepository.findById_CodeGroupAndUseYnTrueOrderByDisplayOrder("GATE_TYPE")

    // 목록 화면(groups.html/details.html)이 게이트 타입 원시값(1/2/3/4)을 그대로 찍지 않고
    // "Speed Gate" 같은 표시명으로 보여줄 수 있도록 원시값→표시명 맵을 노출한다(2026-08-27,
    // "게이트 타입을 선택할 수 없다" 버그 조사 중 함께 발견 — 목록은 값만 나와 어떤 타입인지
    // 바로 알아보기 어려웠다). `code.id.codeCd`가 숫자 문자열이 아닌 코드가 섞여 있으면 그 항목만
    // 조용히 건너뛴다 — toIntOrNull()이 null이면 associate에 넣지 않으므로 예외로 화면 전체가
    // 깨지지 않는다. 호출부가 이미 조회해 둔 [gateTypes] 목록을 그대로 받는다 — 여기서 다시
    // [gateTypes]를 호출하면 화면 1회 렌더링마다 같은 조회(`tb_code`)가 두 번 나가게 된다(코드
    // 리뷰 지적, 2026-08-27).
    fun gateTypeNames(codes: List<CodeMaster> = gateTypes()): Map<Int, String> =
        codes.mapNotNull { code -> code.id.codeCd.toIntOrNull()?.let { it to code.codeName } }.toMap()
}

/**
 * #4 SR_F_SetupGateGroup — 게이트그룹 CRUD.
 * 위치→그룹 2단 콤보 검색 패턴의 1호 구현(계획서 `SR_Speed_Client_전환_계획.md` 5절 공통 패턴).
 */
@Service
class GateGroupService(
    private val groupRepository: GateGroupRepository,
    private val locationRepository: GateLocationRepository,
    private val scopeProvider: AccessScopeProvider,
    private val imageStore: LocationImageStore,
) {
    private fun visible(groups: List<GateGroup>): List<GateGroup> {
        val scope = scopeProvider.current()
        if (!scope.restricted) return groups
        return groups.filter { scope.allows(it.location.locId, it.grpId) }
    }

    private fun requireGroup(grpId: Long) {
        if (!scopeProvider.current().restricted) return
        val group = groupRepository.findByIdWithLocation(grpId) ?: return
        scopeProvider.require(group.location.locId, grpId)
    }

    @Transactional(readOnly = true)
    fun findByLocation(locId: Long?): List<GateGroup> =
        visible(if (locId == null) groupRepository.findAll() else groupRepository.findByLocation_LocId(locId))

    /**
     * 그룹 관리(CRUD) 목록 화면이 아닌 곳(리포트/스케줄/리셋/배치도 등)에서 사용 — '사용=Y'인 그룹만
     * 노출한다(2026-08-20 "예외 없이 전체 목록 조회에 적용" 지시, 단 이 화면 자신의 findByLocation()은
     * 비활성 그룹도 재활성화할 수 있어야 하므로 사용자 확인에 따라 그대로 둔다).
     */
    @Transactional(readOnly = true)
    fun findAllActiveByLocation(locId: Long?): List<GateGroup> =
        visible(if (locId == null) groupRepository.findAllByUseYnTrue() else groupRepository.findByLocation_LocIdAndUseYnTrue(locId))

    /**
     * 그룹 관리(CRUD) 목록 자체의 조회 — 기본은 '사용=Y'인 그룹만 보여주고, [showInactive]가
     * true일 때만 비활성 그룹까지 전부 노출한다(2026-08-20 지시: 관리 화면도 기본은 사용=Y만,
     * 비활성 항목은 별도 보기 기능으로 확인). 비활성 그룹을 재활성화하려면 먼저 이 토글로 찾아야 한다.
     */
    fun findAllForManagement(locId: Long?, showInactive: Boolean): List<GateGroup> =
        if (showInactive) findByLocation(locId) else findAllActiveByLocation(locId)

    // location까지 fetch join된 조회 — 반환값을 뷰 렌더링 단계에서 .location.locName처럼
    // 읽어도 LazyInitializationException이 나지 않는다(2026-08-20 Codex 리뷰 지적, 상세는
    // GateGroupRepository.findByIdWithLocation 주석 참고).
    fun findByIdOrNull(grpId: Long): GateGroup? =
        groupRepository.findByIdWithLocation(grpId)
            ?.takeIf { group ->
                val scope = scopeProvider.current()
                !scope.restricted || scope.allows(group.location.locId, group.grpId)
            }

    // form.locId는 컨트롤러의 @Validated(@NotNull)가 이미 통과시킨 뒤에만 서비스로 들어오지만,
    // Kotlin 타입 자체는 여전히 nullable(Long?)이라 여기서 한 번 더 unwrap한다.

    @Transactional
    fun create(form: GateGroupForm) {
        val locId = requireNotNull(form.locId) { "위치를 선택하세요" }
        // 새 그룹 ID는 아직 범위에 없으므로 그룹이 제한된 사용자는 만들 수 없다.
        scopeProvider.require(locId, null)
        val location = locationRepository.findById(locId).orElseThrow {
            NoSuchElementException("위치를 찾을 수 없습니다: $locId")
        }
        groupRepository.save(
            GateGroup(
                location = location,
                grpName = form.grpName,
                laneCount = form.laneCount,
                linkType = form.linkType,
                useYn = form.useYn,
            ),
        )
    }

    @Transactional
    fun update(grpId: Long, form: GateGroupForm) {
        val locId = requireNotNull(form.locId) { "위치를 선택하세요" }
        requireGroup(grpId)
        scopeProvider.require(locId, grpId)
        val group = groupRepository.findById(grpId).orElseThrow {
            NoSuchElementException("그룹을 찾을 수 없습니다: $grpId")
        }
        if (group.location.locId != locId) {
            val location = locationRepository.findById(locId).orElseThrow {
                NoSuchElementException("위치를 찾을 수 없습니다: $locId")
            }
            group.location = location
            // 게이트가 loc_id를 따로 들고 있어, 같이 옮기지 않으면 옛 위치의 일괄 명령에 계속 포함된다.
            groupRepository.moveDetailsToLocation(grpId, location)
        }
        group.grpName = form.grpName
        group.laneCount = form.laneCount
        group.linkType = form.linkType
        group.useYn = form.useYn
    }

    @Transactional
    fun delete(grpId: Long) {
        requireGroup(grpId)
        groupRepository.deleteById(grpId)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = imageStore.evictGroup(grpId)
        })
    }

    /**
     * #5 SetupLocation 배치도 위 그룹 아이콘 좌표 저장([LocationMapController]에서 호출).
     * 좌표는 항상 [GateLocation.locMapWidth]/[locMapHeight] 원본 이미지 픽셀 기준으로 전달받는다 —
     * 화면 표시 크기와 원본 크기의 스케일 환산은 클라이언트(JS)에서 처리한다(레거시
     * `AddGroupIconToMap`의 scaleW/scaleH 변환과 동일한 책임 분담).
     */
    @Transactional
    fun updatePosition(grpId: Long, x: Int, y: Int) {
        requireGroup(grpId)
        val group = groupRepository.findById(grpId).orElseThrow {
            NoSuchElementException("그룹을 찾을 수 없습니다: $grpId")
        }
        // (0,0)은 미배치를 뜻하므로, 모서리에 놓은 마커는 1픽셀 안쪽에 저장한다.
        val corner = x <= 0 && y <= 0
        group.grpX = if (corner) 1 else x.coerceAtLeast(0)
        group.grpY = if (corner) 1 else y.coerceAtLeast(0)
    }
}

data class GateGroupForm(
    @field:NotNull(message = "위치를 선택하세요")
    var locId: Long? = null,
    @field:NotBlank(message = "그룹명은 필수입니다")
    @field:Size(max = 200, message = "이름은 200자 이하여야 합니다")
    var grpName: String = "",
    @field:Min(value = 1, message = "레인 수는 1 이상이어야 합니다")
    var laneCount: Int = 1,
    var linkType: Int = 1,
    var useYn: Boolean = true,
) {
    /** [kr.co.securance.secuhub.domain.entity.GateGroup] 펜스포스트 규칙(레인수+1) 미리보기용. */
    val physicalGateCountPreview: Int get() = laneCount + 1
}

@Controller
@RequestMapping("/gates/groups")
class GateGroupController(
    private val groupService: GateGroupService,
    private val locationService: GateLocationService,
    private val cameraService: CameraAddressService,
    private val menuProvider: MenuProvider,
    private val imageStore: LocationImageStore,
) {
    /** 그룹 배치도를 로컬 파일로 내려받아 보여 준다. 볼 수 없는 그룹은 그림이 없는 것과 같이 답한다. */
    @GetMapping("/{grpId}/map-image")
    fun mapImage(@PathVariable grpId: Long): String {
        val name = groupService.findByIdOrNull(grpId)?.let { imageStore.resolveGroup(grpId) }
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        return "redirect:/loc-images/$name"
    }

    @GetMapping
    fun list(
        @RequestParam(required = false) locId: Long?,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
    ): String {
        populateCommon(model, locId, showInactive)
        model.addAttribute("form", GateGroupForm(locId = locId))
        return "gates/groups"
    }

    @GetMapping("/{grpId}/edit")
    fun edit(
        @PathVariable grpId: Long,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
    ): String {
        val group = groupService.findByIdOrNull(grpId) ?: return "redirect:/gates/groups"
        populateCommon(model, group.location.locId, showInactive)
        model.addAttribute("editingId", grpId)
        model.addAttribute(
            "form",
            GateGroupForm(
                locId = group.location.locId,
                grpName = group.grpName,
                laneCount = group.laneCount,
                linkType = group.linkType,
                useYn = group.useYn,
            ),
        )
        return "gates/groups"
    }

    @PostMapping
    fun create(
        @Validated @ModelAttribute("form") form: GateGroupForm,
        binding: BindingResult,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (binding.hasErrors()) {
            populateCommon(model, form.locId, showInactive)
            return "gates/groups"
        }
        groupService.create(form)
        redirectAttributes.addFlashAttribute("message", "게이트그룹이 등록되었습니다.")
        return "redirect:/gates/groups" + queryString(form.locId, showInactive)
    }

    @PostMapping("/{grpId}")
    fun update(
        @PathVariable grpId: Long,
        @Validated @ModelAttribute("form") form: GateGroupForm,
        binding: BindingResult,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (binding.hasErrors()) {
            populateCommon(model, form.locId, showInactive)
            model.addAttribute("editingId", grpId)
            return "gates/groups"
        }
        groupService.update(grpId, form)
        redirectAttributes.addFlashAttribute("message", "게이트그룹 정보가 수정되었습니다.")
        return "redirect:/gates/groups" + queryString(form.locId, showInactive)
    }

    @PostMapping("/{grpId}/delete")
    fun delete(
        @PathVariable grpId: Long,
        @RequestParam(required = false) locId: Long?,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        redirectAttributes: RedirectAttributes,
    ): String {
        // 하위 게이트(레인)가 남아있는 그룹을 삭제하면 FK 제약 위반으로
        // DataIntegrityViolationException이 던져진다 — GateLocationController.delete와 동일한
        // 이유로 잡아서 안내 메시지로 바꾼다(2026-08-20 Opus 전체 리뷰 지적).
        try {
            groupService.delete(grpId)
            redirectAttributes.addFlashAttribute("message", "게이트그룹이 삭제되었습니다.")
        } catch (ex: DataIntegrityViolationException) {
            redirectAttributes.addFlashAttribute("error", "하위 게이트(레인)가 남아있어 그룹을 삭제할 수 없습니다.")
        }
        return "redirect:/gates/groups" + queryString(locId, showInactive)
    }

    private fun queryString(locId: Long?, showInactive: Boolean): String {
        val params = buildList {
            locId?.let { add("locId=$it") }
            if (showInactive) add("showInactive=true")
        }
        return if (params.isEmpty()) "" else "?" + params.joinToString("&")
    }

    /**
     * 위치 선택 콤보 목록 — 기본은 활성 위치만 보여주되, 현재 선택된 위치([locId])가 비활성이라
     * 이 목록에 없으면 별도로 조회해 끼워 넣는다(2026-08-20 Codex 리뷰 지적: `showInactive=true`
     * 경로로 비활성 위치에 속한 그룹이 목록에 나타나도, 위치 콤보는 항상 활성 위치만 구성돼 있어
     * 그 그룹을 수정하려 하면 현재 위치에 대응하는 `<option>`이 없어 필수 위치 값이 비거나 다른
     * 활성 위치로 바뀌어 저장될 수 있었다 — 비활성 위치에 속한 그룹을 안전하게 재활성화할 수 없는
     * 문제). `showInactive=true`일 때는 처음부터 비활성 위치까지 전부 보여준다.
     */
    private fun locationOptions(locId: Long?, showInactive: Boolean): List<GateLocation> {
        if (showInactive) return locationService.findAll()
        val active = locationService.findAllActive()
        if (locId == null || active.any { it.locId == locId }) return active
        val selected = locationService.findByIdOrNull(locId) ?: return active
        return active + selected
    }

    private fun populateCommon(model: Model, locId: Long?, showInactive: Boolean) {
        model.addAttribute("cameraIds", cameraService.idsWithCamera("group"))
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "게이트그룹 관리")
        model.addAttribute("allLocations", locationOptions(locId, showInactive))
        model.addAttribute("selectedLocId", locId)
        model.addAttribute("showInactive", showInactive)
        model.addAttribute("groups", groupService.findAllForManagement(locId, showInactive))
        model.addAttribute("groupImageIds", imageStore.groupIdsWithImage())
    }
}
