package kr.co.securance.secuhub.web

import org.springframework.stereotype.Component

/**
 * 목록 화면의 페이지 번호. 실데이터에서는 수천 페이지가 나와, 전부 링크로 만들면 응답이 수 MB가 된다.
 */
@Component("pager")
class Pager {
    fun pages(current: Int, total: Int): List<Int> =
        (sequenceOf(0, total - 1) + (current - WINDOW..current + WINDOW).asSequence())
            .filter { it in 0 until total }
            .distinct()
            .sorted()
            .toList()

    private companion object {
        const val WINDOW = 5
    }
}
