package kr.co.securance.secuhub.web.camera

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kr.co.securance.secuhub.web.gate.CameraAddressService
import kr.co.securance.secuhub.web.gate.CameraRow
import kr.co.securance.secuhub.web.common.GateKey
import kr.co.securance.secuhub.web.menu.MenuProvider
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.Authentication
import org.springframework.security.core.session.SessionRegistry
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.server.ResponseStatusException
import java.io.IOException

/** 주소 없이 화면에 내보내는 카메라 항목. */
data class CameraLink(val kind: String, val id: Long, val name: String)

data class CameraGate(
    val name: String,
    val dtlIp: String,
    val laneNo: Int,
    val type: Int,
    val locId: Long? = null,
    val grpId: Long? = null,
) {
    /** 역방향 개방은 Flap 게이트(gate_type_code=2)만 지원한다. */
    val reverseCapable: Boolean get() = type == 2
    val gateKey: String get() = GateKey.of(dtlIp)
}

@Service
class CameraGateService(private val jdbc: JdbcTemplate) {
    /**
     * 카메라 화면에서 제어할 게이트 — 그룹 카메라는 그룹 전체, 게이트 카메라는 그 게이트 하나다.
     * "전체" 명령이 대시보드에서 제외한 레인까지 가지 않도록 게이트 트리와 같은 조건으로 거른다.
     */
    fun gates(kind: String, id: Long): List<CameraGate> {
        val column = if (kind == "group") "d.grp_id" else "d.dtl_id"
        val sql = "SELECT d.dtl_nm, d.dtl_ip, d.dtl_lane_no, d.dtl_type, d.loc_id, d.grp_id FROM tb_gate_dtl d " +
            "JOIN tb_gate_grp g ON g.grp_id = d.grp_id JOIN tb_gate_loc l ON l.loc_id = d.loc_id " +
            "WHERE d.use_yn = 'Y' AND d.analysis_yn = 'Y' AND g.use_yn = 'Y' AND l.use_yn = 'Y' AND $column = ? " +
            "ORDER BY d.loc_id, d.grp_id, d.dtl_id"
        return jdbc.query(
            sql,
            { rs, _ ->
                CameraGate(rs.getString(1).orEmpty(), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getLong(5), rs.getLong(6))
            },
            id,
        )
    }
}

/**
 * 카메라 영상 보기. 영상은 서버가 중계하므로 카메라 주소(계정 포함 가능)는 브라우저로 나가지 않는다.
 * 게이트 제어는 화면에서 `/api/gate-control/command`를 호출해 기존 권한·화재·재인증 검사를 그대로 탄다.
 */
@Controller
@RequestMapping("/cameras")
class CameraViewController(
    private val addressService: CameraAddressService,
    private val gateService: CameraGateService,
    private val relay: CameraRelay,
    private val menuProvider: MenuProvider,
    private val scopeProvider: AccessScopeProvider,
    private val sessions: SessionRegistry,
    @Value("\${securance.camera.keep-alive-idle-minutes:0}") private val keepAliveIdleMinutes: Long,
) {
    private val logger = LoggerFactory.getLogger(CameraViewController::class.java)

    private fun visibleCameras(): List<CameraRow> {
        val scope = scopeProvider.current()
        return addressService.list().filter { scope.allows(it.locId, it.grpId) }
    }

    private fun find(kind: String, id: Long): CameraRow? = visibleCameras().firstOrNull { it.kind == kind && it.id == id }

    @GetMapping
    fun list(model: Model): String {
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "카메라 보기")
        // 게이트 목록은 화면 어디서나 위치 ID → 그룹 ID → 게이트 ID 순이다.
        val cameras = visibleCameras()
            .filter { it.address.isNotEmpty() }
            .sortedWith(compareByDescending<CameraRow> { it.kind == "group" }.thenBy { it.locId }.thenBy { it.grpId }.thenBy { it.id })
        model.addAttribute("cameras", cameras.map { CameraLink(it.kind, it.id, it.name) })
        return "cameras/index"
    }

    @GetMapping("/{kind}/{id}")
    fun view(@PathVariable kind: String, @PathVariable id: Long, authentication: Authentication?, model: Model): String {
        val camera = find(kind, id) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "대상을 찾을 수 없습니다.")
        val canControl = authentication?.authorities.orEmpty().any { it.authority == "ROLE_CONTROL" || it.authority == "ROLE_ADMIN" }
        val scope = scopeProvider.current()
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "카메라 보기")
        model.addAttribute("camera", CameraLink(camera.kind, camera.id, camera.name))
        model.addAttribute("configured", camera.address.isNotEmpty())
        model.addAttribute("keepAliveIdleMinutes", keepAliveIdleMinutes)
        model.addAttribute("gates", if (canControl) gateService.gates(kind, id).filter { scope.allows(it.locId, it.grpId) } else emptyList())
        return "cameras/view"
    }

    /** 영상을 보는 화면이 주기적으로 부른다. 요청이 들어오는 것만으로 세션 만료 시간이 다시 시작된다. */
    @GetMapping("/keepalive")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun keepAlive() = Unit

    /** 시청하는 동안 요청 스레드를 붙잡고 쓴다(동시 수는 [CameraRelay]가 제한한다). */
    @GetMapping("/{kind}/{id}/stream")
    fun stream(
        @PathVariable kind: String,
        @PathVariable id: Long,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val address = find(kind, id)?.address?.takeIf { it.isNotEmpty() }
        if (address == null) {
            fail(response, HttpStatus.NOT_FOUND, "등록된 카메라가 없습니다.")
            return
        }
        // GET 매핑은 HEAD도 받는다. HEAD는 본문을 버려 시청자가 떠난 것을 알 수 없어 영상을 열지 않는다.
        if (request.method == "HEAD") return
        // 영상을 여는 데 수십 초가 걸릴 수 있어, 그사이의 로그아웃을 놓치지 않게 열기 전에 잡는다.
        val loggedIn = loginCheck(request)
        if (!loggedIn()) {
            fail(response, HttpStatus.UNAUTHORIZED, "로그인이 끝났습니다. 다시 로그인하세요.")
            return
        }
        try {
            // 로그인 없이 여는 설정에서는 접속 주소로 사람을 나눈다.
            relay.open(address, request.userPrincipal?.name ?: request.remoteAddr).use { stream ->
                response.contentType = "multipart/x-mixed-replace;boundary=ffmpeg"
                response.setHeader("Cache-Control", "no-store")
                // 리버스 프록시가 모아서 보내면 영상이 멈춘 것처럼 보인다.
                response.setHeader("X-Accel-Buffering", "no")
                stream.copyTo(response.outputStream, loggedIn)
            }
        } catch (ex: CameraStreamException) {
            // 주소에는 계정이 들어 있을 수 있어 대상 번호만 남긴다.
            logger.warn("카메라 영상을 열지 못했습니다({} {}): {}", kind, id, ex.message)
            fail(response, ex.status, ex.message)
        } catch (ex: IOException) {
            // 창을 닫거나 다른 화면으로 가면 쓰기가 실패한다 — 정상 종료다.
        }
    }

    /**
     * 권한은 요청을 시작할 때만 검사되는데 영상 요청은 끝나지 않는다. 로그아웃이나 다른 곳의 로그인으로
     * 로그인이 끝나면 영상도 끊는다(보는 동안의 세션 만료는 [keepAlive]가 막는다).
     */
    private fun loginCheck(request: HttpServletRequest): () -> Boolean {
        val sessionId = request.getSession(false)?.id
        val live = { sessionId != null && sessions.getSessionInformation(sessionId)?.isExpired == false }
        // 로그인 없이 여는 설정의 익명 요청만 판단할 근거가 없어 끊지 않는다.
        // 로그인한 요청이 레지스트리에 없으면 이미 끝난 로그인이다.
        if (request.userPrincipal == null && !live()) return { true }
        return live
    }

    private fun fail(response: HttpServletResponse, status: HttpStatus, message: String) {
        response.status = status.value()
        response.contentType = "text/plain;charset=UTF-8"
        response.writer.write(message)
    }
}
