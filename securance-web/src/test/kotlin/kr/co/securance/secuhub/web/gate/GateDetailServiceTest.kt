package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.security.scopeProviderOf
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.GateGroupRepository
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 코드 리뷰 지적(2026-08-20) 회귀 방지 테스트 — "예외 없이 모든 목록 조회에 사용/분석 필터를
 * 적용"(2026-08-20 후속 지시)에 따라 [GateDetailService.findAllForManagement]가 필터 없는 쿼리로
 * 새지 않는지 검증한다.
 */
class GateDetailServiceTest {

    /**
     * 코드 리뷰 지적(2026-08-20) — 레인 관리(CRUD) 화면만 Location/Group/User 관리 화면과 달리
     * "비활성 항목 표시" 토글이 없어 비활성/미분석 레인을 재활성화할 방법이 없었다. 토글 추가에
     * 대한 회귀 방지 테스트.
     */
    @Test
    fun `findAllForManagement은 showInactive가 false면 사용·분석 대상만 조회한다`() {
        val detailRepository = mock(GateDetailRepository::class.java)
        val filtered = listOf(mock(GateDetail::class.java))
        `when`(detailRepository.findByGroup_GrpIdAndUseYnTrueAndAnalysisYnTrueOrderByDtlId(1L))
            .thenReturn(filtered)

        val service = GateDetailService(detailRepository, mock(GateGroupRepository::class.java), scopeProviderOf())
        val result = service.findAllForManagement(1L, showInactive = false)

        assertEquals(filtered, result)
        verify(detailRepository, never()).findByGroup_GrpIdOrderByDtlId(1L)
    }

    @Test
    fun `findAllForManagement은 showInactive가 true면 비활성·미분석 레인까지 전부 조회한다`() {
        val detailRepository = mock(GateDetailRepository::class.java)
        val all = listOf(mock(GateDetail::class.java), mock(GateDetail::class.java))
        `when`(detailRepository.findByGroup_GrpIdOrderByDtlId(1L)).thenReturn(all)

        val service = GateDetailService(detailRepository, mock(GateGroupRepository::class.java), scopeProviderOf())
        val result = service.findAllForManagement(1L, showInactive = true)

        assertEquals(all, result)
        verify(detailRepository, never()).findByGroup_GrpIdAndUseYnTrueAndAnalysisYnTrueOrderByDtlId(1L)
    }

    @Test
    fun `findAllForManagement은 grpId가 null이면 showInactive와 무관하게 빈 목록을 반환한다`() {
        val detailRepository = mock(GateDetailRepository::class.java)
        val service = GateDetailService(detailRepository, mock(GateGroupRepository::class.java), scopeProviderOf())

        assertEquals(emptyList(), service.findAllForManagement(null, showInactive = true))
    }

    /**
     * 2026-08-20 사용자 확인 — 스케줄 화면의 레인 콤보는 예약 명령이 analysisYn과 무관하게 적용
     * 대상이므로(ScheduleApplyService.targets 참고) useYn만 확인하고 analysisYn은 확인하지 않는다.
     */
    @Test
    fun `findByGroupForSchedule은 사용=Y만 확인하고 분석 여부는 확인하지 않는다`() {
        val detailRepository = mock(GateDetailRepository::class.java)
        val all = listOf(mock(GateDetail::class.java))
        `when`(detailRepository.findByGroup_GrpIdAndUseYnTrue(1L)).thenReturn(all)

        val service = GateDetailService(detailRepository, mock(GateGroupRepository::class.java), scopeProviderOf())
        val result = service.findByGroupForSchedule(1L)

        assertEquals(all, result)
        verify(detailRepository, never()).findByGroup_GrpIdAndUseYnTrueAndAnalysisYnTrueOrderByDtlId(1L)
    }

    @Test
    fun `findByGroupForSchedule은 grpId가 null이면 조회 없이 빈 목록을 반환한다`() {
        val detailRepository = mock(GateDetailRepository::class.java)
        val service = GateDetailService(detailRepository, mock(GateGroupRepository::class.java), scopeProviderOf())

        assertEquals(emptyList(), service.findByGroupForSchedule(null))
    }

    private fun updateWith(ip: String): GateDetail {
        val detailRepository = mock(GateDetailRepository::class.java)
        val location = GateLocation(locId = 1L, locName = "L")
        val group = GateGroup(grpId = 1L, location = location, grpName = "G")
        val detail = GateDetail(dtlId = 5L, location = location, group = group, dtlIp = "192.168.0.10", dtlLaneNo = 1, dtlType = 1)
        `when`(detailRepository.findById(5L)).thenReturn(Optional.of(detail))
        val service = GateDetailService(detailRepository, mock(GateGroupRepository::class.java), scopeProviderOf())
        try {
            service.update(5L, GateDetailForm(grpId = 1L, dtlIp = ip, dtlLaneNo = 2, dtlType = 1))
        } catch (ex: MaskedIpException) {
            assertEquals("192.168.0.10" to 1, detail.dtlIp to detail.dtlLaneNo, "거부한 수정은 아무 값도 바꾸지 않는다")
            throw ex
        }
        return detail
    }

    @Test
    fun `수정 화면이 돌려보낸 가린 IP는 등록된 IP를 그대로 둔다`() {
        val detail = updateWith("*.*.0.10")
        assertEquals("192.168.0.10" to 2, detail.dtlIp to detail.dtlLaneNo)
        assertEquals("10.1.0.10", updateWith("10.1.0.10").dtlIp)
    }

    @Test
    fun `가린 채로 바꾼 IP는 저장하지 않는다`() {
        assertFailsWith<MaskedIpException> { updateWith("*.*.0.11") }
        val service = GateDetailService(mock(GateDetailRepository::class.java), mock(GateGroupRepository::class.java), scopeProviderOf())
        assertFailsWith<MaskedIpException> { service.create(GateDetailForm(grpId = 1L, dtlIp = "*.*.0.11", dtlType = 1)) }
    }
}
