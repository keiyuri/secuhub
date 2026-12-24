package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.GateTimeZone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.test.context.TestPropertySource

@DataJpaTest
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class GateTimeZoneRepositoryTest {
    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var repository: GateTimeZoneRepository

    @Test
    fun `읽은 값 그대로인 행만 바로잡는다`() {
        val id = entityManager.persistAndFlush(GateTimeZone(timezoneName = "출근", timezoneHexData = "00-06")).timezoneId!!

        assertEquals(0, repository.updateSentHex(id, "0007", "00-05"), "그사이 바뀐 행은 덮어쓰지 않는다")
        assertEquals(1, repository.updateSentHex(id, "0007", "00-06"))

        entityManager.clear()
        assertEquals("0007", repository.findById(id).get().timezoneHexData)
    }
}
