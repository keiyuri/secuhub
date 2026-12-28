package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.TestJpaApplication
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.TestPropertySource
import java.nio.file.Path
import java.util.UUID
import javax.sql.DataSource

/** DB(`tb_gate_loc.loc_file`)에 있는 배치도를 서버 로컬 폴더로 내려받아 쓰는 [LocationImageStore] 시험. */
@DataJpaTest
@ContextConfiguration(classes = [TestJpaApplication::class])
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class LocationImageStoreTest {

    @Autowired
    private lateinit var locationRepository: GateLocationRepository

    @Autowired
    private lateinit var dataSource: DataSource

    @TempDir
    private lateinit var imageDir: Path

    private lateinit var store: LocationImageStore

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
    private val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9)

    @BeforeEach
    fun setUp() {
        store = LocationImageStore(dataSource, imageDir.toString())
    }

    private fun location(locMap: String?, blob: ByteArray? = null): Long {
        val locId = locationRepository.saveAndFlush(GateLocation(locName = "테스트위치", locMap = locMap)).locId!!
        if (blob != null) putBlob(locId, blob)
        return locId
    }

    private fun putBlob(locId: Long, blob: ByteArray) {
        JdbcTemplate(dataSource).update("UPDATE tb_gate_loc SET loc_file = ? WHERE loc_id = ?", blob, locId)
    }

    private fun files() = imageDir.toFile().list()!!.toList()

    @Test
    fun `DB에 있는 배치도는 로컬에 내려받아 그 파일 이름을 돌려준다`() {
        val locId = location("대지 71.png", png)

        val name = store.resolve(locId, "대지 71.png")!!

        assertTrue(name.startsWith("db-loc$locId-") && name.endsWith(".png"), name)
        assertArrayEquals(png, imageDir.resolve(name).toFile().readBytes())
        assertEquals(listOf(name), files())
    }

    @Test
    fun `내려받은 파일이 있으면 다시 쓰지 않고 지워졌으면 다시 내려받는다`() {
        val locId = location("map.png", png)
        val first = store.resolve(locId, "map.png")!!

        assertEquals(first, store.resolve(locId, "map.png"))

        assertTrue(imageDir.resolve(first).toFile().delete())
        val again = store.resolve(locId, "map.png")!!
        assertArrayEquals(png, imageDir.resolve(again).toFile().readBytes())
    }

    @Test
    fun `DB의 그림이 바뀌면 새로 내려받고 이전 파일을 지운다`() {
        val locId = location("map.png", png)
        val first = store.resolve(locId, "map.png")!!

        putBlob(locId, jpg)
        val second = store.resolve(locId, "map.png")!!

        assertNotEquals(first, second)
        assertTrue(second.endsWith(".jpg"), second)
        assertEquals(listOf(second), files())
    }

    @Test
    fun `크기와 수정 시각이 그대로여도 그림 내용이 바뀌면 새로 내려받는다`() {
        val locId = location("map.png", png)
        store.resolve(locId, "map.png")
        val changed = png.copyOf().also { it[it.lastIndex] = 7 }

        putBlob(locId, changed)

        assertArrayEquals(changed, imageDir.resolve(store.resolve(locId, "map.png")!!).toFile().readBytes())
        assertEquals(1, files().size)
    }

    @Test
    fun `배치도를 DB에 저장하면 그 내용을 내려받아 쓴다`() {
        val locId = location("web-x.png")

        assertTrue(store.saveLocation(locId, png))

        assertArrayEquals(png, imageDir.resolve(store.resolve(locId, "web-x.png")!!).toFile().readBytes())
    }

    @Test
    fun `그룹 배치도는 DB에서 내려받고 그림이 있는 그룹을 알려 준다`() {
        val jdbc = JdbcTemplate(dataSource)
        val locId = location("map.png")
        fun group(blob: ByteArray?): Long {
            jdbc.update("INSERT INTO tb_gate_grp (loc_id, grp_nm, grp_file) VALUES (?, ?, ?)", locId, "그룹", blob)
            return jdbc.queryForObject("SELECT MAX(grp_id) FROM tb_gate_grp", Long::class.java)!!
        }
        val withImage = group(jpg)
        val without = group(null)

        val name = store.resolveGroup(withImage)!!

        assertTrue(name.startsWith("db-grp$withImage-") && name.endsWith(".jpg"), name)
        assertArrayEquals(jpg, imageDir.resolve(name).toFile().readBytes())
        assertNull(store.resolveGroup(without))
        assertEquals(setOf(withImage), store.groupIdsWithImage())
    }

    @Test
    fun `loc_map 이름이 같아도 위치마다 자기 그림을 쓴다`() {
        val a = location("sample_map.png", png)
        val b = location("sample_map.png", jpg)

        assertArrayEquals(png, imageDir.resolve(store.resolve(a, "sample_map.png")!!).toFile().readBytes())
        assertArrayEquals(jpg, imageDir.resolve(store.resolve(b, "sample_map.png")!!).toFile().readBytes())
        assertEquals(2, files().size)
    }

    @Test
    fun `웹에서 올린 배치도는 DB에 남은 옛 그림 대신 로컬 파일만 쓴다`() {
        val uploaded = "${UUID.randomUUID()}.png"
        val locId = location(uploaded, png)

        assertNull(store.resolve(locId, uploaded), "다른 서버에서 올린 파일이 없을 때 옛 그림을 보여 주면 안 된다")

        imageDir.resolve(uploaded).toFile().writeBytes(png)
        assertEquals(uploaded, store.resolve(locId, uploaded))
        assertEquals(listOf(uploaded), files())
    }

    @Test
    fun `DB에 그림이 없거나 이미지가 아니면 loc_map 이름의 로컬 파일을 쓴다`() {
        val empty = location("manual.png")
        val broken = location("manual.png", "<html></html>".toByteArray())

        assertNull(store.resolve(empty, "manual.png"))
        assertNull(store.resolve(broken, "manual.png"))
        assertEquals(emptyList<String>(), files())

        imageDir.resolve("manual.png").toFile().writeBytes(png)
        assertEquals("manual.png", store.resolve(empty, "manual.png"))
        assertEquals("manual.png", store.resolve(broken, "manual.png"))
    }

    @Test
    fun `loc_map이 폴더 밖을 가리키면 없는 것으로 본다`(@TempDir outside: Path) {
        val victim = outside.resolve("victim.txt").toFile().apply { writeText("비밀") }
        val escaped = imageDir.relativize(victim.toPath()).toString()

        assertNull(store.resolve(location(escaped), escaped))
        assertFalse(files().contains("victim.txt"))
    }

    @Test
    fun `loc_file 컬럼이 없는 DB에서는 로컬 파일만 쓴다`() {
        val legacy = DriverManagerDataSource("jdbc:h2:mem:no-loc-file-${UUID.randomUUID()};DB_CLOSE_DELAY=-1", "sa", "")
        JdbcTemplate(legacy).apply {
            execute("CREATE ALIAS MD5 FOR \"kr.co.securance.secuhub.web.gate.TestSqlFunctions.md5\"")
            execute("CREATE TABLE tb_gate_loc (loc_id BIGINT PRIMARY KEY)")
            execute("CREATE TABLE tb_gate_grp (grp_id BIGINT PRIMARY KEY)")
        }
        imageDir.resolve("manual.png").toFile().writeBytes(png)

        val legacyStore = LocationImageStore(legacy, imageDir.toString())
        assertEquals("manual.png", legacyStore.resolve(1L, "manual.png"))
        assertFalse(legacyStore.saveLocation(1L, png))
        assertNull(legacyStore.resolveGroup(1L))
        assertEquals(emptySet<Long>(), legacyStore.groupIdsWithImage())
    }
}
