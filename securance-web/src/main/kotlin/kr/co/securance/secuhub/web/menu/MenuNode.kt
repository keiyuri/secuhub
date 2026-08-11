package kr.co.securance.secuhub.web.menu

/**
 * 사이드바 메뉴 모델(계획서 5.1절 — adminlte-react의 `MenuNode` 판별 유니온을 Kotlin sealed
 * interface로 이식). 재귀 Thymeleaf 프래그먼트(`fragments/sidebar.html`)가 이 구조를 그대로 렌더링한다.
 */
sealed interface MenuNode {
    data class Header(val text: String) : MenuNode

    /**
     * @param enabled 대응 컨트롤러가 아직 없는 메뉴는 `false`로 두면 사이드바가 링크를 죽이고
     *   "준비중" 배지를 붙인다. 1차 스캐폴드는 대시보드 외 화면이 미구현이라 클릭 시 404가 나므로,
     *   메뉴 구조(레거시 화면 목록)는 그대로 노출하되 이동만 막는다(README "범위 밖" 목록과 대응).
     */
    data class Item(
        val text: String,
        val href: String,
        val icon: String? = null,
        val badge: String? = null,
        val enabled: Boolean = true,
    ) : MenuNode

    data class Group(
        val text: String,
        val icon: String? = null,
        val children: List<MenuNode>,
    ) : MenuNode
}
