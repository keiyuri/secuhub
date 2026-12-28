package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.TestJpaApplication
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.GateGroupRepository
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.transaction.TestTransaction
import java.io.File
import java.nio.file.Path
import java.util.UUID
import javax.sql.DataSource

/**
 * 위치·그룹을 삭제할 때 서버에 남는 배치도 파일을 정리하는지 본다. 파일 삭제는 되돌릴 수 없으므로
 * 커밋된 뒤에만 일어나야 해서, [TestTransaction]으로 커밋 시점을 직접 정한다.
 */
@DataJpaTest
@ContextConfiguration(classes = [TestJpaApplication::class])
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class GateImageCleanupTest {

    @Autowired
    private lateinit var locationRepository: GateLocationRepository

    @Autowired
    private lateinit var groupRepository: GateGroupRepository

    @Autowired
    private lateinit var dataSource: DataSource

    @TempDir
    private lateinit var imageDir: Path

    private lateinit var locationService: GateLocationService
    private lateinit var groupService: GateGroupService

    @BeforeEach
    fun setUp() {
        val imageStore = LocationImageStore(dataSource, imageDir.toString())
        locationService = GateLocationService(locationRepository, scopeProviderOf(), imageStore)
        groupService = GateGroupService(groupRepository, locationRepository, scopeProviderOf(), imageStore)
    }

    private fun image(name: String): File = imageDir.resolve(name).toFile().apply { writeBytes(byteArrayOf(1)) }

    private fun location(locMap: String?): GateLocation =
        locationRepository.saveAndFlush(GateLocation(locName = "삭제시험", locMap = locMap))

    private fun commit() {
        TestTransaction.flagForCommit()
        TestTransaction.end()
    }

    @Test
    fun `위치를 삭제하면 DB에 적힌 배치도 파일과 내려받아 둔 파일을 커밋 뒤에 지운다`() {
        val name = "web-${UUID.randomUUID()}.png"
        val uploaded = image(name)
        val location = location(name)
        val cached = image("db-loc${location.locId}-hash-x.png")
        val otherCached = image("db-loc${location.locId}0-hash-x.png")

        locationService.delete(location.locId!!)

        assertTrue(uploaded.exists() && cached.exists(), "커밋 전에는 지우면 안 된다")
        commit()
        assertFalse(uploaded.exists())
        assertFalse(cached.exists())
        assertTrue(otherCached.exists(), "다른 위치의 파일은 남아야 한다")
    }

    @Test
    fun `삭제가 롤백되면 배치도 파일을 지우지 않는다`() {
        val name = "${UUID.randomUUID()}.png"
        val file = image(name)
        val location = location(name)

        locationService.delete(location.locId!!)
        TestTransaction.flagForRollback()
        TestTransaction.end()

        assertTrue(file.exists())
    }

    @Test
    fun `다른 위치가 같은 파일 이름을 쓰면 그 파일은 남긴다`() {
        val name = "대지 ${UUID.randomUUID()}.png"
        val shared = image(name)
        val remaining = location(name)

        locationService.delete(location(name).locId!!)
        commit()

        assertTrue(shared.exists())
        locationRepository.deleteById(remaining.locId!!)
    }

    @Test
    fun `그룹을 삭제하면 내려받아 둔 그룹 배치도를 지운다`() {
        val location = location(null)
        val group = groupRepository.saveAndFlush(GateGroup(location = location, grpName = "삭제시험"))
        val cached = image("db-grp${group.grpId}-hash-x.png")

        groupService.delete(group.grpId!!)
        commit()

        assertFalse(cached.exists())
        locationRepository.deleteById(location.locId!!)
    }
}
