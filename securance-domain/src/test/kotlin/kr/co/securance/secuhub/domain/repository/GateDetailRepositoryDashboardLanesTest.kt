package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.entity.NetState
import kr.co.securance.secuhub.domain.entity.NetStateId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.test.context.TestPropertySource

@DataJpaTest
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class GateDetailRepositoryDashboardLanesTest {

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var repository: GateDetailRepository

    private lateinit var location: GateLocation
    private lateinit var group: GateGroup

    @BeforeEach
    fun setUp() {
        location = entityManager.persistAndFlush(GateLocation(locName = "본관"))
        group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층"))
    }

    private fun gate(ip: String, useYn: Boolean = true, analysisYn: Boolean = true) = entityManager.persistAndFlush(
        GateDetail(
            location = location, group = group, dtlIp = ip, dtlLaneNo = 1, dtlType = 1,
            dtlName = "게이트", useYn = useYn, analysisYn = analysisYn,
        ),
    )

    private fun state(ip: String, value: String, grpOffset: Long = 0) = entityManager.persistAndFlush(
        NetState(
            id = NetStateId(ip, 1, requireNotNull(location.locId), requireNotNull(group.grpId) + grpOffset),
            dtlState = value, serverIp = "10.0.0.1", appliedSeq = 1,
        ),
    )

    @Test
    fun `게이트를 옮기거나 지운 뒤 남은 상태 행은 현재 상태로 쓰지 않는다`() {
        gate("192.168.0.10")
        state("192.168.0.10", "N")
        state("192.168.0.10", "Y", grpOffset = 100) // 옮기기 전 그룹
        state("192.168.0.99", "Y") // 삭제된 게이트
        entityManager.clear()

        assertEquals(listOf("192.168.0.10" to "N"), repository.findDashboardLanes().map { it.dtlIp to it.state })
    }

    @Test
    fun `상태 행이 없는 장치는 상태를 null로 돌려준다`() {
        gate("192.168.0.10")
        entityManager.clear()

        assertEquals(listOf<String?>(null), repository.findDashboardLanes().map { it.state })
    }

    @Test
    fun `위치나 그룹의 사용을 끄면 장치가 사용 중이어도 뺀다`() {
        gate("192.168.0.10")
        group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "2층", useYn = false))
        gate("192.168.0.11")
        location = entityManager.persistAndFlush(GateLocation(locName = "별관", useYn = false))
        group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "1층"))
        gate("192.168.0.12")
        entityManager.clear()

        assertEquals(listOf("192.168.0.10"), repository.findDashboardLanes().map { it.dtlIp })
    }

    @Test
    fun `사용이나 분석을 끈 장치는 뺀다`() {
        gate("192.168.0.10", useYn = false)
        gate("192.168.0.11", analysisYn = false)
        entityManager.clear()

        assertEquals(0, repository.findDashboardLanes().size)
    }
}
