package kr.co.securance.secuhub.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PagerTest {
    private val pager = Pager()

    @Test
    fun `페이지가 많아도 처음과 끝, 현재 주변만 보여준다`() {
        assertEquals(listOf(0, 45, 46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 1189), pager.pages(50, 1190))
    }

    @Test
    fun `적으면 전부 보여준다`() {
        assertEquals(listOf(0, 1, 2), pager.pages(0, 3))
    }

    @Test
    fun `범위를 벗어난 현재 페이지에서도 존재하는 페이지만 보여준다`() {
        assertEquals(listOf(0, 2), pager.pages(99, 3))
    }
}
