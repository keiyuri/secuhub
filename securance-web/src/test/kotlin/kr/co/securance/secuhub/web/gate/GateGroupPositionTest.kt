package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.GateGroupRepository
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import java.util.Optional

/** 공유 DB의 다른 클라이언트는 (0,0)을 미배치로 보고 음수 좌표를 거부한다. */
class GateGroupPositionTest {

    private val location = GateLocation(locId = 1L, locName = "위치")
    private val group = GateGroup(grpId = 2L, location = location, grpName = "그룹")
    private val repository = mock(GateGroupRepository::class.java).also {
        `when`(it.findById(2L)).thenReturn(Optional.of(group))
    }
    private val service = GateGroupService(repository, mock(GateLocationRepository::class.java), scopeProviderOf(), mock(LocationImageStore::class.java))

    @Test
    fun `새 그룹의 좌표는 미배치 값인 0,0이다`() {
        assertEquals(0 to 0, group.grpX to group.grpY)
    }

    @Test
    fun `지도 모서리에 놓은 그룹은 미배치로 읽히지 않는 좌표로 저장한다`() {
        service.updatePosition(2L, 0, 0)

        assertEquals(1 to 1, group.grpX to group.grpY)
    }

    @Test
    fun `음수 좌표는 0으로 맞춘다`() {
        service.updatePosition(2L, -5, 30)

        assertEquals(0 to 30, group.grpX to group.grpY)
    }
}
