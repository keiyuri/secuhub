package kr.co.securance.secuhub.web.menu

import kr.co.securance.secuhub.web.security.effectiveRoles
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

/** 1차 스캐폴드 사이드바 메뉴 — 후속 작업에서 DB(권한별 메뉴) 기반으로 대체 가능. */
@Component
class MenuProvider {
    /** `SecurityConfig`가 막는 화면은 메뉴에도 보이지 않게 한다. */
    fun menu(): List<MenuNode> {
        val roles = SecurityContextHolder.getContext().authentication.effectiveRoles()
        fun allowed(node: MenuNode) = node !is MenuNode.Item || REQUIRED_ROLE[node.href]?.let { it in roles } != false
        val visible = allItems()
            .map { if (it is MenuNode.Group) it.copy(children = it.children.filter(::allowed)) else it }
            .filter { allowed(it) && (it !is MenuNode.Group || it.children.isNotEmpty()) }
        // 항목이 모두 빠진 구역의 제목은 남기지 않는다.
        return visible.filterIndexed { index, node ->
            node !is MenuNode.Header || visible.getOrNull(index + 1).let { it != null && it !is MenuNode.Header }
        }
    }

    private fun allItems(): List<MenuNode> = listOf(
        MenuNode.Header("모니터링"),
        MenuNode.Item("대시보드", "/dashboard", icon = "bi-speedometer2"),
        MenuNode.Group(
            "게이트 관리",
            icon = "bi-door-open",
            // 레거시 SR_Speed_Client는 대시보드 메뉴에서 이 7개 화면을 전부 팝업(SR_F_SetupLocation,
            // SR_F_SetupGateGroup 등)으로 띄웠다. 사이드바 클릭 시 전체 페이지 이동 대신 모달 팝업으로
            // 열리도록 popup=true를 붙인다 — 컨트롤러/템플릿/URL은 변경하지 않고 진입 경로만 바꾼다
            // (gate-popup-modal.js가 클릭을 가로채 iframe 모달로 연다).
            children = listOf(
                MenuNode.Item("위치", "/gates/locations", popup = true),
                MenuNode.Item("게이트그룹", "/gates/groups", popup = true),
                MenuNode.Item("게이트 상세", "/gates/details", popup = true),
                MenuNode.Item("카메라 보기", "/cameras", popup = true),
                MenuNode.Item("카메라 주소", "/gates/cameras", popup = true),
                // 버그 수정(2026-08-11, B5): 전용 컨트롤러 없이 /gates/net-state로 링크돼 있어 404였다.
                // 온라인/오프라인 연결 상태를 실제로 보여주는 화면은 /gates/reset(GateResetGridService가
                // tb_net_state를 레인별 online 컬럼으로 노출)이라 그쪽으로 재연결한다.
                MenuNode.Item("연결 상태", "/gates/reset", popup = true),
                MenuNode.Item("게이트 제어", "/gates/control", popup = true),
                MenuNode.Item("일괄 리셋", "/gates/reset", popup = true),
                MenuNode.Item("스케줄/타임존", "/schedule", popup = true),
            ),
        ),
        MenuNode.Header("조회/통계"),
        MenuNode.Item("이용자 통계", "/reports/access", icon = "bi-graph-up"),
        MenuNode.Item("이벤트 이력", "/reports/events", icon = "bi-list-check"),
        MenuNode.Item("통신/운영 로그", "/reports/logs", icon = "bi-journal-text"),
        MenuNode.Item("수신 로그(GATE_LOG)", "/reports/gate-logs", icon = "bi-file-earmark-binary"),
        MenuNode.Header("운영"),
        MenuNode.Item("제어 명령 이력", "/control/history", icon = "bi-terminal"),
        MenuNode.Item("사용자 관리", "/admin/users", icon = "bi-people"),
        MenuNode.Item("DB 정리", "/admin/maintenance", icon = "bi-database-gear"),
    )

    private companion object {
        val REQUIRED_ROLE = mapOf("/control/history" to "ROLE_CONTROL", "/admin/users" to "ROLE_ADMIN", "/admin/maintenance" to "ROLE_ADMIN", "/gates/cameras" to "ROLE_ADMIN", "/cameras" to "ROLE_VIEW")
    }
}
