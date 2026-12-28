package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.web.security.scopeProviderOf
import kr.co.securance.secuhub.TestJpaApplication
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.transaction.TestTransaction
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.UUID
import javax.imageio.ImageIO
import javax.sql.DataSource

/**
 * [GateLocationService.uploadMap]의 기존 배치도 파일 삭제 타이밍 회귀 테스트(Opus 리뷰 지적,
 * 2026-09-02).
 *
 * 이 파일시스템 삭제는 DB 트랜잭션과 원자적으로 묶이지 않는 부수효과다 — 엔티티 필드 갱신
 * "전에" 즉시 지우면, 이후(같은 트랜잭션 안에서 이 메서드 뒤에 붙는 로직 실패 등 어떤 이유로든)
 * 트랜잭션이 롤백될 때 DB는 옛 파일명을 계속 가리키는데 실제 파일은 이미 사라진 "유령 참조"
 * 상태가 된다 — 배치도를 다시 열어도 이미지가 표시되지 않는, 이번에 조사한 사용자 증상과 정확히
 * 같은 결과를 만든다. `uploadMap`은 옛 파일 삭제를 `TransactionSynchronization.afterCommit()`으로
 * 미뤄 이를 막는다 — 커밋 전에는 옛 파일이 그대로 남아 있어야 하고, 커밋된 뒤에만 지워져야 한다.
 *
 * `@DataJpaTest`는 기본적으로 각 테스트를 트랜잭션으로 감싸고 끝나면 롤백하므로(그래서
 * `afterCommit()`이 자연히 발동하지 않는다), [TestTransaction]으로 커밋 시점을 직접 제어해
 * "커밋 전에는 파일이 남아 있다 → 커밋하면 지워진다"는 순서 자체를 검증한다.
 */
@DataJpaTest
@ContextConfiguration(classes = [TestJpaApplication::class])
@TestPropertySource(
    properties = [
        "spring.jpa.hibernate.ddl-auto=none",
    ],
)
class GateLocationServiceUploadMapTest {

    @Autowired
    private lateinit var locationRepository: GateLocationRepository

    @Autowired
    private lateinit var dataSource: DataSource

    @TempDir
    private lateinit var imageDir: Path

    private lateinit var service: GateLocationService

    @BeforeEach
    fun setUp() {
        val imageStore = LocationImageStore(dataSource, imageDir.toString())
        service = GateLocationService(locationRepository, scopeProviderOf(), imageStore)
    }

    private fun pngBytes(width: Int = 10, height: Int = 10): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY)
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    @Test
    fun `업로드 성공 후 커밋되기 전까지는 기존 배치도 파일이 남아 있다가 커밋되면 삭제된다`() {
        // 기존에 업로드돼 있던 배치도 파일을 물리적으로 재현.
        val oldName = "web-${UUID.randomUUID()}.png"
        val oldFile = imageDir.resolve(oldName).toFile()
        oldFile.writeBytes(pngBytes())
        val location = locationRepository.saveAndFlush(
            GateLocation(locName = "테스트위치", locMap = oldName, locMapWidth = 10, locMapHeight = 10),
        )

        val newFile = MockMultipartFile("file", "new.png", "image/png", pngBytes())
        service.uploadMap(location.locId!!, newFile)

        // 커밋 전 — DB 엔티티는 이미 새 파일명을 가리키지만, 옛 파일은 아직 지워지지 않아야 한다
        // (그래야 이 시점에서 무슨 이유로든 롤백돼도 DB와 파일 상태가 계속 일치한다).
        assertTrue(oldFile.exists(), "커밋 전에는 옛 배치도 파일이 삭제되면 안 된다")

        TestTransaction.flagForCommit()
        TestTransaction.end()

        // 커밋 후 — 더 이상 참조되지 않는 옛 파일이 실제로 정리돼야 한다.
        assertFalse(oldFile.exists(), "커밋 후에는 옛 배치도 파일이 삭제돼야 한다")
    }

    @Test
    fun `웹이 만들지 않은 이름의 파일은 다른 위치가 함께 쓸 수 있으므로 지우지 않는다`() {
        val shared = imageDir.resolve("대지 71.png").toFile().apply { writeBytes(pngBytes()) }
        val location = locationRepository.saveAndFlush(GateLocation(locName = "테스트위치", locMap = shared.name))

        service.uploadMap(location.locId!!, MockMultipartFile("file", "new.png", "image/png", pngBytes()))
        TestTransaction.flagForCommit()
        TestTransaction.end()

        assertTrue(shared.exists())
    }

    @Test
    fun `업로드가 커밋되면 DB에서 내려받아 둔 파일도 지운다`() {
        val location = locationRepository.saveAndFlush(GateLocation(locName = "테스트위치", locMap = "legacy.png"))
        val cached = imageDir.resolve("db-loc${location.locId}-1-0-x.png").toFile().apply { writeBytes(pngBytes()) }

        service.uploadMap(location.locId!!, MockMultipartFile("file", "new.png", "image/png", pngBytes()))
        TestTransaction.flagForCommit()
        TestTransaction.end()

        assertFalse(cached.exists())
    }

    @Test
    fun `업로드한 배치도는 DB에도 저장되어 다른 서버에서도 내려받는다`(@TempDir otherServer: Path) {
        val bytes = pngBytes()
        val location = upload(bytes)

        val elsewhere = LocationImageStore(dataSource, otherServer.toString())
        val name = elsewhere.resolve(location.locId!!, location.locMap)!!

        assertArrayEquals(bytes, otherServer.resolve(name).toFile().readBytes())
    }

    @Test
    fun `저장된 배치도 이름이 폴더 밖을 가리키면 그 파일을 지우지 않고 없는 것으로 본다`(@TempDir outside: Path) {
        // loc_map은 레거시 클라이언트도 쓰는 공유 DB 값이라 이 앱이 만든 이름이라고 믿을 수 없다.
        val victim = outside.resolve("victim.txt").toFile().apply { writeText("지우면 안 됨") }
        val escaped = imageDir.relativize(victim.toPath()).toString()
        val location = locationRepository.saveAndFlush(GateLocation(locName = "테스트위치", locMap = escaped))
        assertNull(service.mapImageName(location))
        service.uploadMap(location.locId!!, MockMultipartFile("file", "new.png", "image/png", pngBytes()))
        TestTransaction.flagForCommit()
        TestTransaction.end()

        assertTrue(victim.exists())
    }

    @Test
    fun `업로드가 롤백되면 새로 쓴 파일을 남기지 않는다`() {
        upload(pngBytes())
        TestTransaction.flagForRollback()
        TestTransaction.end()

        assertEquals(0, imageDir.toFile().list()!!.size)
    }

    @Test
    fun `파일을 쓰다가 실패하면 잘린 파일을 남기지 않는다`() {
        val location = locationRepository.saveAndFlush(GateLocation(locName = "테스트위치"))
        // 디스크가 가득 찬 상황: 일부만 쓰고 실패한다.
        val failing = object : MockMultipartFile("file", "new.png", "image/png", pngBytes()) {
            override fun transferTo(dest: File) {
                dest.writeBytes(byteArrayOf(1, 2, 3))
                throw IOException("디스크 공간 부족")
            }
        }

        assertThrows(IOException::class.java) { service.uploadMap(location.locId!!, failing) }

        assertEquals(0, imageDir.toFile().list()!!.size)
    }

    @Test
    fun `화면에 보여 줄 수 없는 형식은 확장자를 바꿔 올려도 거부한다`() {
        // ImageIO는 TIFF도 읽지만 브라우저와 레거시 클라이언트는 png 이름의 TIFF를 보여 주지 못한다.
        val tiff = ByteArrayOutputStream().use { out ->
            assertTrue(ImageIO.write(BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "tiff", out))
            out.toByteArray()
        }

        assertThrows(IllegalArgumentException::class.java) { upload(tiff) }

        assertEquals(0, imageDir.toFile().list()!!.size)
    }

    private fun upload(bytes: ByteArray, name: String = "new.png"): GateLocation {
        val location = locationRepository.saveAndFlush(GateLocation(locName = "테스트위치"))
        service.uploadMap(location.locId!!, MockMultipartFile("file", name, "image/png", bytes))
        return location
    }

    @Test
    fun `가로나 세로가 한도를 넘는 이미지는 거부하고 파일을 남기지 않는다`() {
        for ((width, height) in listOf(8001 to 1, 1 to 8001)) {
            val ex = assertThrows(IllegalArgumentException::class.java) { upload(pngBytes(width, height)) }
            assertTrue(ex.message!!.contains("8000"), ex.message)
        }
        assertEquals(0, imageDir.toFile().list()!!.size)
    }

    @Test
    fun `한도와 같은 크기는 받고 원본 크기를 기록한다`() {
        val location = upload(pngBytes(8000, 3))

        assertEquals(8000, location.locMapWidth)
        assertEquals(3, location.locMapHeight)
    }

    @Test
    fun `헤더만 있고 내용이 잘린 이미지는 거부하고 파일을 남기지 않는다`() {
        val bytes = pngBytes(500, 500)

        assertThrows(Exception::class.java) { upload(bytes.copyOf(45)) }

        assertEquals(0, imageDir.toFile().list()!!.size)
    }

    @Test
    fun `이미지가 아닌 파일은 거부하고 파일을 남기지 않는다`() {
        assertThrows(IllegalArgumentException::class.java) { upload("not image".toByteArray()) }

        assertEquals(0, imageDir.toFile().list()!!.size)
    }
}
