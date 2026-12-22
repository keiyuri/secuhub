package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.entity.NetState
import kr.co.securance.secuhub.domain.entity.NetStateId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.test.context.TestPropertySource

@DataJpaTest
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class NetStateRegisteredCountTest {

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var repository: NetStateRepository

    @Test
    fun `게이트를 옮기거나 지운 뒤 남은 행은 온라인 수에 넣지 않는다`() {
        val location = entityManager.persistAndFlush(GateLocation(locName = "본관"))
        val group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층"))
        entityManager.persistAndFlush(
            GateDetail(location = location, group = group, dtlIp = "192.168.0.10", dtlLaneNo = 1, dtlType = 1),
        )
        val locId = requireNotNull(location.locId)
        val grpId = requireNotNull(group.grpId)
        // 현재 소속 1건, 옮기기 전 그룹 1건, 삭제된 게이트 1건
        for (id in listOf(
            NetStateId("192.168.0.10", 1, locId, grpId),
            NetStateId("192.168.0.10", 1, locId, grpId + 100),
            NetStateId("192.168.0.99", 1, locId, grpId),
        )) {
            entityManager.persistAndFlush(NetState(id = id, dtlState = "Y", serverIp = "10.0.0.1", appliedSeq = 1))
        }
        entityManager.clear()

        assertEquals(1L, repository.countRegisteredByDtlState("Y"))
    }
}
