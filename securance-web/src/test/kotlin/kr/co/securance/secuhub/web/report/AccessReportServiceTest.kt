package kr.co.securance.secuhub.web.report

import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.data.domain.Pageable
import java.time.LocalDate

class AccessReportServiceTest {
    private val pageables = mutableListOf<Pageable>()

    // 조회 결과가 아니라 넘긴 정렬만 본다. null 반환으로 인한 예외는 무시한다.
    private val repository: OprStatusRepository = Mockito.mock(OprStatusRepository::class.java) { call ->
        call.arguments.filterIsInstance<Pageable>().forEach { pageables += it }
        null
    }
    private val service = AccessReportService(repository, Mockito.mock(AccessScopeProvider::class.java))

    @Test
    fun `화면과 엑셀은 기본 키 전체로 정렬해 페이지 사이에 행이 겹치거나 빠지지 않는다`() {
        val day = LocalDate.of(2026, 12, 24)
        runCatching { service.search(1L, 2L, day, day, 0) }
        runCatching { service.searchForExport(1L, 2L, day, day) }

        assertEquals(2, pageables.size)
        pageables.forEach { pageable ->
            assertEquals(
                listOf("id.oprDate: DESC", "id.oprSeq: DESC", "id.dtlIp: ASC", "id.dtlLaneNo: ASC"),
                pageable.sort.map { it.toString() }.toList(),
            )
        }
    }
}
