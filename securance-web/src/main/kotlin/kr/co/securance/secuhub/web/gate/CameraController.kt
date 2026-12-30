package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import kr.co.securance.secuhub.web.security.effectiveRoles
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.net.URI

/** [kind]는 `group` 또는 `gate`. */
data class CameraRow(
    val kind: String,
    val id: Long,
    val name: String,
    val address: String,
    val locId: Long? = null,
    val grpId: Long? = null,
)

/**
 * 카메라 주소 관리. `rtsp_addr`는 원본 시스템의 컬럼이라, 컬럼이 없는 DB에서도 다른 게이트 조회가
 * 실패하지 않도록 엔티티에 매핑하지 않고 여기서만 직접 읽고 쓴다.
 */
@Service
class CameraAddressService(private val jdbc: JdbcTemplate) {
    private val logger = LoggerFactory.getLogger(CameraAddressService::class.java)

    fun list(): List<CameraRow> =
        query("group", "SELECT grp_id, grp_nm, rtsp_addr, loc_id, grp_id FROM tb_gate_grp WHERE use_yn = 'Y' ORDER BY grp_nm") +
            query("gate", "SELECT dtl_id, dtl_nm, rtsp_addr, loc_id, grp_id FROM tb_gate_dtl WHERE use_yn = 'Y' ORDER BY dtl_nm")

    private fun query(kind: String, sql: String): List<CameraRow> =
        jdbc.query(sql) { rs, _ ->
            CameraRow(kind, rs.getLong(1), rs.getString(2).orEmpty(), rs.getString(3)?.takeUnless { it == UNSET }.orEmpty(), rs.getLong(4), rs.getLong(5))
        }

    /**
     * 목록 화면에 "카메라 보기"를 달 대상. 카메라 화면 권한(ROLE_VIEW)이 없으면 비운다.
     * 카메라 컬럼이 없는 DB에서도 게이트 목록은 열려야 하므로 조회 실패는 삼키고 기록한다.
     */
    fun idsWithCamera(kind: String): Set<Long> {
        if ("ROLE_VIEW" !in SecurityContextHolder.getContext().authentication.effectiveRoles()) return emptySet()
        return runCatching { list().filter { it.kind == kind && it.address.isNotEmpty() }.map { it.id }.toSet() }
            .getOrElse {
                logger.warn("카메라 주소를 읽지 못해 카메라 보기 버튼을 숨깁니다: {}", it.javaClass.simpleName)
                emptySet()
            }
    }

    fun save(kind: String, id: Long, address: String, userId: String) {
        val value = normalize(address)
        val sql = when (kind) {
            "group" -> "UPDATE tb_gate_grp SET rtsp_addr = ?, mod_user = ? WHERE grp_id = ?"
            "gate" -> "UPDATE tb_gate_dtl SET rtsp_addr = ?, mod_user = ? WHERE dtl_id = ?"
            else -> throw IllegalArgumentException("대상 구분이 올바르지 않습니다.")
        }
        require(jdbc.update(sql, value, userId.take(MOD_USER_LENGTH), id) == 1) { "대상을 찾을 수 없습니다." }
    }

    companion object {
        /** 원본 시스템의 "미설정" 값. */
        const val UNSET = "NA"
        private const val MAX_LENGTH = 200
        private const val MOD_USER_LENGTH = 20
        private val SCHEMES = setOf("rtsp", "rtsps", "http", "https")

        fun normalize(address: String): String {
            val value = address.trim()
            if (value.isEmpty()) return UNSET
            require(value.length <= MAX_LENGTH) { "주소는 ${MAX_LENGTH}자 이하여야 합니다." }
            val uri = runCatching { URI(value) }.getOrNull()
            require(uri?.scheme?.lowercase() in SCHEMES && !uri?.authority.isNullOrBlank()) {
                "rtsp, rtsps, http, https 형식의 주소를 입력하세요."
            }
            return value
        }
    }
}

@Controller
@RequestMapping("/gates/cameras")
class CameraController(
    private val cameraService: CameraAddressService,
    private val menuProvider: MenuProvider,
    private val scopeProvider: AccessScopeProvider,
) {
    /** 주소에는 장비 계정이 들어 있을 수 있어, 권한 범위 밖은 보여주지도 바꾸지도 않는다. */
    private fun visibleRows(): List<CameraRow> {
        val scope = scopeProvider.current()
        return cameraService.list().filter { scope.allows(it.locId, it.grpId) }
    }

    @GetMapping
    fun list(model: Model): String {
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "카메라 주소")
        model.addAttribute("rows", visibleRows())
        return "gates/cameras"
    }

    @PostMapping
    fun save(
        @RequestParam kind: String,
        @RequestParam id: Long,
        @RequestParam address: String,
        authentication: Authentication?,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (scopeProvider.current().restricted && visibleRows().none { it.kind == kind && it.id == id }) {
            throw AccessDeniedException("권한 범위를 벗어난 대상입니다.")
        }
        try {
            cameraService.save(kind, id, address, authentication?.name ?: "system")
            redirectAttributes.addFlashAttribute("message", "카메라 주소를 저장했습니다.")
        } catch (ex: IllegalArgumentException) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.message)
        }
        return "redirect:/gates/cameras"
    }
}
