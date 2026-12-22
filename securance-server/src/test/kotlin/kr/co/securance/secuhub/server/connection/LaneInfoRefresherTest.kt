package kr.co.securance.secuhub.server.connection

import kotlinx.coroutines.runBlocking
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.GateLaneInfo
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import kotlin.test.Test

class LaneInfoRefresherTest {
    private val cached = GateLaneInfo(locId = 1, grpId = 1, dtlId = 1, dtlLaneNo = 1, dtlType = 1, analysisYn = true)
    private val state = mock(GateConnectionState::class.java).also {
        `when`(it.dtlIp).thenReturn("10.0.0.1")
        `when`(it.laneInfo).thenReturn(listOf(cached))
    }
    private val registry = mock(GateConnectionRegistry::class.java).also {
        `when`(it.allConnections()).thenReturn(listOf(state))
    }
    private val repository = mock(GateDetailRepository::class.java)
    private val refresher = LaneInfoRefresher(registry, repository)

    @Test
    fun `장비 정보가 그대로면 연결을 유지한다`() = runBlocking<Unit> {
        `when`(repository.findLaneInfoByDtlIp("10.0.0.1")).thenReturn(listOf(cached))

        refresher.refresh()

        verify(registry, never()).closeConnectionIfCurrent("10.0.0.1", state)
    }

    @Test
    fun `그룹이 바뀌면 연결을 끊는다`() = runBlocking<Unit> {
        `when`(repository.findLaneInfoByDtlIp("10.0.0.1")).thenReturn(listOf(cached.copy(grpId = 2)))

        refresher.refresh()

        verify(registry).closeConnectionIfCurrent("10.0.0.1", state)
    }
}
