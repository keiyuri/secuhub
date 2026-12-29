package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.web.security.AccessScope
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 지도 마커의 장치 수가 대시보드 배너와 같은 기준(분석=Y)인지 확인한다. */
class LocationStatusServiceTest {

    private val location = GateLocation(locId = 1L, locName = "본관")
    private val faults = mutableListOf<Array<Any>>()

    private fun gate(grpId: Long, lane: Int, analysisYn: Boolean) = GateDetail(
        location = location, group = GateGroup(grpId = grpId, location = location, grpName = "그룹$grpId"),
        dtlIp = "192.168.0.10", dtlLaneNo = lane, dtlType = 1, analysisYn = analysisYn,
    )

    private fun statusOf(vararg gates: GateDetail): List<GroupStatus> {
        val details = mock(GateDetailRepository::class.java)
        `when`(details.findByLocation_LocIdAndUseYnTrue(1L)).thenReturn(gates.toList())
        val analysis = mock(DataReceiveAnalysisRepository::class.java) { call ->
            if (call.method.name == "countOpenAlarmsByGroup") emptyList<Array<Any>>() else faults.toList()
        }
        val scope = mock(AccessScopeProvider::class.java)
        `when`(scope.current()).thenReturn(AccessScope.UNRESTRICTED)
        return LocationStatusService(details, mock(NetStateRepository::class.java), analysis, scope).statusOf(1L)
    }

    @Test
    fun `분석을 끈 장치는 장치 수와 미연결 수에 넣지 않는다`() {
        assertEquals(
            listOf(GroupStatus(10L, total = 1, offline = 1, faults = 0)),
            statusOf(gate(10L, 1, analysisYn = true), gate(10L, 2, analysisYn = false)),
        )
    }

    @Test
    fun `분석하는 장치가 없는 그룹은 정상으로 보이지 않게 빼되 장애가 있으면 남긴다`() {
        faults += arrayOf<Any>(20L, 3L)

        assertEquals(
            listOf(GroupStatus(20L, total = 0, offline = 0, faults = 3)),
            statusOf(gate(10L, 1, analysisYn = false), gate(20L, 2, analysisYn = false)),
        )
    }
}
