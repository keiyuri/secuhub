package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.security.AccessScopeProvider
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.NotBlank
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.springframework.dao.DataIntegrityViolationException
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
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.io.File
import java.util.UUID
import javax.imageio.ImageIO

/**
 * #5 SR_F_SetupLocation — 위치 이름 CRUD(#4 SetupGateGroup이 필요로 하는 최소 범위, Phase 2에서
 * 우선 이관)에 더해, Phase 6에서 배치도 이미지 업로드 + 그룹 좌표 배치([LocationMapController])를
 * 추가했다. 레거시의 개별 장비 아이콘 드래그앤드롭·구역(전체) 맵 계층은 옮기지 않았다 — 스키마에
 * 장비별 좌표 컬럼(`dtl_map_x`/`dtl_map_y`)이 애초에 없고, 이 화면의 실사용 목적(운영자가 "이 위치에
 * 어떤 그룹들이 있는지" 한눈에 보는 것)에는 위치 배치도 + 그룹 아이콘 배치만으로 충분하다고 판단했다
 * (2026-08-06, 범위 축소 — Phase 5의 SR_F_Schedule 죽은 코드 배제와 동일한 성격의 자체 판단이며
 * 사용자 확인 없이 진행했다. 상세는 `docs/SR_Speed_Client_전환_계획.md` 참고).
 */
@Service
class GateLocationService(
    private val locationRepository: GateLocationRepository,
    private val scopeProvider: AccessScopeProvider,
    private val imageStore: LocationImageStore,
) {
    fun findAll(): List<GateLocation> = visible(locationRepository.findAll(org.springframework.data.domain.Sort.by("locName")))

    /**
     * 위치 관리(CRUD) 목록 화면이 아닌 곳(리포트/스케줄/리셋/그룹 관리의 위치 드롭다운 등)에서 사용 —
     * '사용=Y'인 위치만 노출한다(2026-08-20 "예외 없이 전체 목록 조회에 적용" 지시, 단 이 화면
     * 자신의 findAll()은 비활성 위치도 재활성화할 수 있어야 하므로 사용자 확인에 따라 그대로 둔다).
     */
    fun findAllActive(): List<GateLocation> = visible(locationRepository.findByUseYnTrueOrderByLocName())

    private fun visible(locations: List<GateLocation>): List<GateLocation> {
        val scope = scopeProvider.current()
        return locations.filter { scope.allowsLocation(it.locId) }
    }

    /**
     * 위치 관리(CRUD) 목록 자체의 조회 — 기본은 '사용=Y'만 보여주고, [showInactive]가 true일
     * 때만 비활성 위치까지 전부 노출한다(2026-08-20 지시: 관리 화면도 기본은 사용=Y만, 비활성
     * 항목은 별도 보기 기능으로 확인). 비활성 위치를 재활성화하려면 먼저 이 토글로 찾아야 한다.
     */
    fun findAllForManagement(showInactive: Boolean): List<GateLocation> =
        if (showInactive) findAll() else findAllActive()

    fun findByIdOrNull(locId: Long): GateLocation? =
        locationRepository.findById(locId).orElse(null)?.takeIf { scopeProvider.current().allowsLocation(it.locId) }

    /**
     * 화면에 보여 줄 로컬 배치도 파일 이름. 없으면 null이다.
     *
     * [GateLocation.locMap]이 채워져 있어도 그 파일이 이 서버에 있다는 보장은 없다. 원본이 DB에 있으면
     * 내려받고([LocationImageStore]), 그래도 없으면 화면이 깨진 `<img>` 대신 원인을 안내할 수 있게 한다.
     */
    fun mapImageName(location: GateLocation): String? =
        imageStore.resolve(requireNotNull(location.locId), location.locMap)

    @Transactional
    fun create(form: GateLocationForm) {
        // 새 위치는 제한된 사용자의 범위에 들어갈 수 없다.
        scopeProvider.requireUnrestricted()
        locationRepository.save(GateLocation(locName = form.locName, useYn = form.useYn))
    }

    @Transactional
    fun update(locId: Long, form: GateLocationForm) {
        scopeProvider.requireLocation(locId)
        val location = locationRepository.findById(locId).orElseThrow {
            NoSuchElementException("위치를 찾을 수 없습니다: $locId")
        }
        location.locName = form.locName
        location.useYn = form.useYn
        // mod_date는 DB에 ON UPDATE 트리거가 없어 직접 갱신해야 한다(GateLocationRepository.touchModDate 참고).
        locationRepository.touchModDate(locId)
    }

    @Transactional
    fun delete(locId: Long) {
        scopeProvider.requireLocation(locId)
        // 레거시 원본 파일명은 여러 위치가 함께 쓸 수 있어, 이 위치만 쓰는 파일인지 삭제 전에 확인한다.
        val ownFile = locationRepository.findById(locId).orElse(null)?.locMap
            ?.takeUnless { locationRepository.existsByLocMapAndLocIdNot(it, locId) }
        locationRepository.deleteById(locId)
        // 파일 삭제는 되돌릴 수 없어, 소속 그룹 때문에 삭제가 실패하는 경우를 생각해 커밋 뒤로 미룬다.
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = imageStore.deleteLocation(locId, ownFile)
        })
    }

    /**
     * 배치도 이미지를 저장하고 원본 가로/세로(px)를 [GateLocation.locMapWidth]/[locMapHeight]에
     * 기록한다(레거시가 `pnlMap.BackgroundImage.Save(...)` 저장 시 파일명만 남기고 크기는 별도로
     * 다시 읽던 것과 달리, 업로드 시점에 한 번에 계산해 둔다). 파일명은 원본 확장자를 유지한 채
     * UUID로 새로 부여한다 — 레거시(원본 파일명 그대로 저장, 충돌 시 덮어쓰기 없음 가정)와 달리
     * 동시에 여러 사용자가 업로드해도 충돌하지 않도록 하기 위함(레거시 그대로 재현 원칙의 예외 —
     * 물리 프로토콜이 아닌 순수 웹 인프라 영역이라 안전 우선으로 개선).
     */
    @Transactional
    fun uploadMap(locId: Long, file: MultipartFile) {
        scopeProvider.requireLocation(locId)
        require(!file.isEmpty) { "이미지 파일을 선택하세요" }
        val location = locationRepository.findById(locId).orElseThrow {
            NoSuchElementException("위치를 찾을 수 없습니다: $locId")
        }

        // 확장자를 클라이언트가 보낸 원본 파일명에서 그대로 가져오면, 유효한 이미지 바이트 뒤에
        // HTML/스크립트를 이어붙인 폴리글롯 파일이 ImageIO 검증을 통과한 채 `.html`/`.svg` 등으로
        // 저장되어 정적 서빙(/loc-images/**) 시 그대로 실행될 수 있다(저장형 XSS). 허용 확장자를
        // 화이트리스트로 강제해 이를 차단한다.
        val ext = file.originalFilename?.substringAfterLast('.', "")?.lowercase().orEmpty()
        require(ext in ALLOWED_IMAGE_EXTENSIONS) { "지원하지 않는 파일 형식입니다(png/jpg/jpeg/gif/bmp만 가능)" }
        val fileName = "${LocationImageStore.WEB_PREFIX}${UUID.randomUUID()}.$ext"
        val target = requireNotNull(imageStore.file(fileName))
        target.parentFile.mkdirs()

        // 쓰기 실패(디스크 부족 등)나 ImageIO 판독 실패(비이미지 업로드 등) 시 target 파일이 어디에도
        // 참조되지 않은 채 디스크에 고아로 남는다 — 실패 케이스가 반복되면 loc-images 디렉터리에 쓰레기가
        // 쌓이므로 예외를 던지기 전에 반드시 지운다.
        val bytes: ByteArray
        val (width, height) = try {
            file.transferTo(target)
            bytes = target.readBytes()
            // ImageIO는 TIFF처럼 브라우저·레거시 클라이언트가 못 보여 주는 형식도 읽으므로 내용의 서명을 따로 확인한다.
            require(imageStore.isDisplayable(bytes)) { "지원하지 않는 파일 형식입니다(png/jpg/jpeg/gif/bmp만 가능)" }
            verifiedImageSize(target)
        } catch (e: Exception) {
            target.delete()
            throw e
        }

        // 버그 수정(Opus 리뷰 지적, 2026-09-02): 기존 이미지 파일 삭제는 파일시스템에 대한
        // 즉시·비가역 부수효과라 DB 트랜잭션과 원자적으로 묶이지 않는다 — 엔티티 필드 갱신 "전에"
        // 여기서 바로 지우면, 이후(같은 트랜잭션 안에서 이 메서드 뒤에 붙는 로직 실패, 커밋 시점의
        // 제약조건 위반 등 어떤 이유로든) 트랜잭션이 롤백될 때 DB는 옛 파일명을 계속 가리키는데
        // 실제 파일은 이미 사라진 "유령 참조" 상태가 된다 — 배치도를 다시 열어도 이미지가 표시되지
        // 않는, 이번에 조사한 증상과 정확히 같은 결과를 만든다. 트랜잭션이 실제로 커밋된 뒤에만
        // 옛 파일을 지우도록 삭제를 afterCommit으로 미룬다(커밋 전에는 옛 파일이 그대로 남아 있어
        // 롤백돼도 DB와 파일 상태가 계속 일치한다).
        val oldFileName = location.locMap

        // DB 저장이 실패하는 경우까지 정리해야 하므로, DB에 쓰기 전에 등록한다.
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCompletion(status: Int) {
                // 결과를 알 수 없는 상태(STATUS_UNKNOWN)에서는 DB가 새 이름을 가리킬 수 있어 지우지 않는다.
                if (status == TransactionSynchronization.STATUS_ROLLED_BACK) target.delete()
            }

            override fun afterCommit() {
                oldFileName?.takeIf(imageStore::isWebUpload)?.let(imageStore::file)?.takeIf { it.isFile }?.delete()
                // 새 업로드가 DB의 옛 그림을 대신하므로 내려받아 둔 파일도 필요 없다.
                imageStore.evict(locId)
            }
        })
        imageStore.saveLocation(locId, bytes)
        location.locMap = fileName
        location.locMapWidth = width
        location.locMapHeight = height
        // Codex 리뷰 지적(2026-09-09): mod_date 직접 갱신을 update()에만 넣으면 배치도만 새로
        // 업로드한 경우 mod_date가 갱신되지 않는다 — 이 엔티티를 변경하는 모든 경로에서 호출한다.
        locationRepository.touchModDate(locId)
    }

    /**
     * 이미지의 가로·세로(px). 작은 파일도 픽셀 수가 크면 펼칠 때 메모리를 다 쓸 수 있고, 게이트 서버가 같은
     * JVM에서 돌므로 헤더의 크기를 먼저 확인한다. 내용이 깨졌는지는 픽셀을 건너뛰며 줄여 읽어 확인한다.
     */
    private fun verifiedImageSize(file: File): Pair<Int, Int> {
        val unreadable = "이미지 파일을 읽을 수 없습니다(지원하지 않는 형식일 수 있습니다)"
        val input = requireNotNull(ImageIO.createImageInputStream(file)) { unreadable }
        return input.use {
            val reader = requireNotNull(ImageIO.getImageReaders(input).asSequence().firstOrNull()) { unreadable }
            try {
                reader.input = input
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                require(width <= MAX_IMAGE_SIDE && height <= MAX_IMAGE_SIDE) {
                    "이미지가 너무 큽니다(${width}×$height). 가로와 세로는 각각 ${MAX_IMAGE_SIDE}픽셀 이하여야 합니다"
                }
                val step = maxOf(1, maxOf(width, height) / VERIFY_SIDE)
                reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
                width to height
            } finally {
                reader.dispose()
            }
        }
    }

    companion object {
        private val ALLOWED_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp")

        /** SecurePro 서버의 배치도 한도와 같다. */
        private const val MAX_IMAGE_SIDE = 8000

        /** 내용 확인용으로 줄여 읽을 때의 대략적인 한 변 크기. */
        private const val VERIFY_SIDE = 1000
    }
}

data class GateLocationForm(
    @field:NotBlank(message = "위치명은 필수입니다")
    @field:Size(max = 200, message = "이름은 200자 이하여야 합니다")
    var locName: String = "",
    var useYn: Boolean = true,
)

@Controller
@RequestMapping("/gates/locations")
class GateLocationController(
    private val locationService: GateLocationService,
    private val menuProvider: MenuProvider,
) {
    @GetMapping
    fun list(@RequestParam(required = false, defaultValue = "false") showInactive: Boolean, model: Model): String {
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "위치 관리")
        model.addAttribute("locations", locationService.findAllForManagement(showInactive))
        model.addAttribute("showInactive", showInactive)
        model.addAttribute("form", GateLocationForm())
        return "gates/locations"
    }

    @GetMapping("/{locId}/edit")
    fun edit(
        @PathVariable locId: Long,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
    ): String {
        val location = locationService.findByIdOrNull(locId)
            ?: return "redirect:/gates/locations"
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "위치 관리")
        model.addAttribute("locations", locationService.findAllForManagement(showInactive))
        model.addAttribute("showInactive", showInactive)
        model.addAttribute("editingId", locId)
        model.addAttribute("form", GateLocationForm(locName = location.locName, useYn = location.useYn))
        return "gates/locations"
    }

    @PostMapping
    fun create(
        @Validated @ModelAttribute("form") form: GateLocationForm,
        binding: BindingResult,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (binding.hasErrors()) {
            model.addAttribute("menu", menuProvider.menu())
            model.addAttribute("pageTitle", "위치 관리")
            model.addAttribute("locations", locationService.findAllForManagement(showInactive))
            model.addAttribute("showInactive", showInactive)
            return "gates/locations"
        }
        locationService.create(form)
        redirectAttributes.addFlashAttribute("message", "위치가 등록되었습니다.")
        return "redirect:/gates/locations?showInactive=$showInactive"
    }

    @PostMapping("/{locId}")
    fun update(
        @PathVariable locId: Long,
        @Valid @ModelAttribute("form") form: GateLocationForm,
        binding: BindingResult,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        model: Model,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (binding.hasErrors()) {
            model.addAttribute("menu", menuProvider.menu())
            model.addAttribute("pageTitle", "위치 관리")
            model.addAttribute("locations", locationService.findAllForManagement(showInactive))
            model.addAttribute("showInactive", showInactive)
            model.addAttribute("editingId", locId)
            return "gates/locations"
        }
        locationService.update(locId, form)
        redirectAttributes.addFlashAttribute("message", "위치 정보가 수정되었습니다.")
        return "redirect:/gates/locations?showInactive=$showInactive"
    }

    @PostMapping("/{locId}/delete")
    fun delete(
        @PathVariable locId: Long,
        @RequestParam(required = false, defaultValue = "false") showInactive: Boolean,
        redirectAttributes: RedirectAttributes,
    ): String {
        // 하위 그룹/게이트가 남아있는 위치를 삭제하면 FK 제약(fk_gate_dtl_loc 등) 위반으로
        // DataIntegrityViolationException이 던져진다 — 잡지 않으면 500 에러 페이지로 직행한다
        // (2026-08-20 Opus 전체 리뷰 지적). UserController.delete와 동일한 패턴으로 안내 메시지로
        // 바꾼다.
        try {
            locationService.delete(locId)
            redirectAttributes.addFlashAttribute("message", "위치가 삭제되었습니다.")
        } catch (ex: DataIntegrityViolationException) {
            redirectAttributes.addFlashAttribute("error", "하위 그룹/게이트가 남아있어 위치를 삭제할 수 없습니다.")
        }
        return "redirect:/gates/locations?showInactive=$showInactive"
    }
}
