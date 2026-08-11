package kr.co.securance.secuhub.web.menu

import org.springframework.stereotype.Component

/**
 * 1차 스캐폴드 사이드바 메뉴 — 후속 작업에서 DB(권한별 메뉴) 기반으로 대체 가능.
 *
 * `enabled = false`인 항목은 아직 대응 컨트롤러가 없어 클릭하면 404가 나는 화면이다.
 * 메뉴에서 삭제하지 않고 비활성("준비중")으로 남겨 두는 이유는, 이 목록 자체가 레거시
 * `SR_Speed_Client`의 화면 구성을 그대로 반영한 이식 로드맵이기 때문이다(README "범위 밖" 목록).
 * 컨트롤러를 추가할 때 이 플래그만 지우면 된다.
 */
@Component
class MenuProvider {
    fun menu(): List<MenuNode> = listOf(
        MenuNode.Header("모니터링"),
        MenuNode.Item("대시보드", "/dashboard", icon = "bi-speedometer2"),
        MenuNode.Group(
            "게이트 관리",
            icon = "bi-door-open",
            children = listOf(
                MenuNode.Item("위치/그룹", "/gates/locations", enabled = false),
                MenuNode.Item("게이트 상세", "/gates/details", enabled = false),
                MenuNode.Item("연결 상태", "/gates/net-state", enabled = false),
            ),
        ),
        MenuNode.Header("운영"),
        MenuNode.Item("제어 명령 이력", "/control/history", icon = "bi-terminal", enabled = false),
        MenuNode.Item("사용자 관리", "/admin/users", icon = "bi-people", enabled = false),
    )
}
