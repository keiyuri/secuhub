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

    @Test
    fun `조회가 세 번 연속 실패하면 나머지 게이트는 다음 주기로 미룬다`() = runBlocking<Unit> {
        // DB 장애 때 게이트마다 연결 대기 시간을 다 쓰면 같은 스레드를 쓰는 대시보드 갱신·알림까지 멈춘다.
        val states = (1..5).map { n -> mock(GateConnectionState::class.java).also { `when`(it.dtlIp).thenReturn("10.0.0.$n") } }
        `when`(registry.allConnections()).thenReturn(states)
        (1..5).forEach { `when`(repository.findLaneInfoByDtlIp("10.0.0.$it")).thenThrow(IllegalStateException("DB 끊김")) }

        refresher.refresh()

        verify(repository).findLaneInfoByDtlIp("10.0.0.3")
        verify(repository, never()).findLaneInfoByDtlIp("10.0.0.4")
        states.forEach { verify(registry, never()).closeConnectionIfCurrent(it.dtlIp, it) }
    }
}
