package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.test.context.TestPropertySource

/**
 * 화면이 값을 주지 않는 컬럼이 운영 계열 DB의 `NOT NULL` 정의에 걸리지 않는지 확인한다.
 * Hibernate가 NULL을 INSERT 문에 넣으면 DB 기본값이 적용되지 않고 저장이 실패한다.
 */
@DataJpaTest
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class GateInsertDefaultsTest {

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Test
    fun `이름만 준 위치를 저장하면 지도 컬럼에 DB 기본값이 들어간다`() {
        val saved = entityManager.persistAndFlush(GateLocation(locName = "위치"))
        entityManager.clear()

        val found = requireNotNull(entityManager.find(GateLocation::class.java, requireNotNull(saved.locId)))

        assertEquals("", found.locMap)
        assertEquals(0, found.locMapWidth)
        assertEquals(0, found.locMapHeight)
    }

    @Test
    fun `이름과 시리얼 번호 없이 게이트를 저장할 수 있다`() {
        val location = entityManager.persistAndFlush(GateLocation(locName = "위치"))
        val group = entityManager.persistAndFlush(GateGroup(location = location, grpName = "그룹"))
        val saved = entityManager.persistAndFlush(
            GateDetail(location = location, group = group, dtlIp = "10.0.0.9", dtlLaneNo = 1, dtlType = 1),
        )
        entityManager.clear()

        val found = requireNotNull(entityManager.find(GateDetail::class.java, requireNotNull(saved.dtlId)))

        assertEquals("", found.dtlName)
        assertEquals(1, found.dtlNo)
    }
}
