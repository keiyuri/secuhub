package kr.co.securance.secuhub.web.gate

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.BadSqlGrammarException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.sql.DataSource

/**
 * 배치도 이미지를 서버 로컬 폴더에서 쓰게 한다. 레거시 클라이언트는 원본을 `tb_gate_loc.loc_file`·
 * `tb_gate_grp.grp_file`(MEDIUMBLOB)에 넣으므로, 화면이 처음 필요로 할 때 내려받아 두고 이후에는 그 파일을 쓴다.
 * DB에 쓰는 것은 웹에서 올린 위치 배치도뿐이다([saveLocation]).
 *
 * 엔티티에 매핑하지 않고 JDBC로 읽는 이유: 이 컬럼이 없는 DB(Flyway V1로 만든 새 설치)에서도 위치 조회가
 * 깨지지 않아야 하고, 목록 조회 때마다 수 MB를 함께 읽지 않아야 한다.
 */
@Component
class LocationImageStore(
    dataSource: DataSource,
    @Value("\${securance.location.image-dir:./data/loc-images}") private val imageDir: String,
) {
    private val jdbc = JdbcTemplate(dataSource)

    /** 화면에 쓸 위치 배치도의 로컬 파일 이름. 보여 줄 그림이 없으면 null이다. */
    fun resolve(locId: Long, locMap: String?): String? {
        // 예전 웹 업로드(UUID만 있는 이름)는 loc_file을 갱신하지 않았다. 이때 DB 그림을 쓰면 옛 배치도가 나온다.
        val localOnly = locMap != null && LOCAL_ONLY_NAME.matches(locMap)
        if (!localOnly) {
            export(LOCATION, locId)?.let { return it }
        }
        return locMap?.takeIf { file(it)?.isFile == true }
    }

    /** 화면에 쓸 그룹 배치도의 로컬 파일 이름. 그룹 배치도는 DB에만 있다. */
    fun resolveGroup(grpId: Long): String? = export(GROUP, grpId)

    /** 그림이 있는 그룹. 목록에서 원본을 읽지 않고 링크를 보여 줄 대상을 고른다. */
    fun groupIdsWithImage(): Set<Long> = ifColumnExists(emptySet()) {
        jdbc.queryForList("SELECT grp_id FROM tb_gate_grp WHERE OCTET_LENGTH(grp_file) > 0", Long::class.javaObjectType)
            .filterNotNull().toSet()
    }

    /**
     * 웹에서 올린 배치도를 레거시 클라이언트와 다른 서버도 볼 수 있게 DB에 저장한다. 호출자의 트랜잭션에 참여한다.
     * `loc_file` 컬럼이 없는 DB면 false를 돌려주고, 그림은 이 서버의 로컬 파일로만 남는다.
     */
    fun saveLocation(locId: Long, bytes: ByteArray): Boolean = ifColumnExists(false) {
        jdbc.update("UPDATE tb_gate_loc SET loc_file = ? WHERE loc_id = ?", bytes, locId) > 0
    }

    /** 내용의 서명이 화면에 보여 줄 수 있는 이미지 형식인지. */
    fun isDisplayable(bytes: ByteArray): Boolean = extensionOf(bytes) != null

    /**
     * 웹 업로드가 붙인 이름인지. 그 밖의 이름(레거시 원본 파일명 등)은 여러 위치가 같은 파일을 가리킬 수 있어
     * 새 업로드 때 지우면 안 된다.
     */
    fun isWebUpload(fileName: String): Boolean = LOCAL_ONLY_NAME.matches(fileName.removePrefix(WEB_PREFIX))

    /** loc_map은 레거시 클라이언트도 쓰는 공유 DB 값이라, 배치도 폴더 바로 아래를 가리킬 때만 파일로 다룬다. */
    fun file(fileName: String): File? {
        val dir = directory()
        return File(dir, fileName).normalize().takeIf { it.parentFile == dir }
    }

    /** DB에서 내려받아 둔 이 위치의 파일을 지운다. */
    fun evict(locId: Long) = deleteCached(LOCATION.prefix(locId), keepPrefix = null)

    /** DB에서 내려받아 둔 이 그룹의 파일을 지운다. */
    fun evictGroup(grpId: Long) = deleteCached(GROUP.prefix(grpId), keepPrefix = null)

    /** 삭제한 위치의 파일을 지운다. [locMap]은 다른 위치가 쓰지 않는 이름일 때만 넘긴다. */
    fun deleteLocation(locId: Long, locMap: String?) {
        locMap?.let(::file)?.takeIf { it.isFile }?.delete()
        evict(locId)
    }

    private fun deleteCached(prefix: String, keepPrefix: String?) {
        directory().listFiles { f ->
            f.name.startsWith(prefix) && (keepPrefix == null || !f.name.startsWith(keepPrefix))
        }?.forEach { it.delete() }
    }

    private fun export(source: Source, id: Long): String? {
        // 해시만 먼저 읽어, 그림이 그대로면 원본을 다시 가져오지 않는다.
        val hash = ifColumnExists(null) {
            jdbc.query(
                "SELECT MD5(${source.column}) FROM ${source.table} WHERE ${source.key} = ? AND OCTET_LENGTH(${source.column}) > 0",
                { rs, _ -> rs.getString(1) },
                id,
            ).firstOrNull()
        } ?: return null

        val prefix = "${source.prefix(id)}$hash-"
        directory().list()?.firstOrNull { it.startsWith(prefix) && !it.endsWith(TEMP_SUFFIX) }?.let { return it }

        val bytes = jdbc.query(
            "SELECT ${source.column} FROM ${source.table} WHERE ${source.key} = ?",
            { rs, _ -> rs.getBytes(1) },
            id,
        ).firstOrNull() ?: return null
        val extension = extensionOf(bytes)
        if (extension == null) {
            log.warn("{} {}의 DB 배치도는 지원하는 이미지 형식이 아닙니다", source.table, id)
            return null
        }
        // /loc-images/**는 위치 권한을 따지지 않으므로, 이름을 추측할 수 없게 임의 값을 붙인다.
        // 같은 내용을 동시에 내려받은 다른 요청의 파일은 지우지 않는다.
        return write("$prefix${UUID.randomUUID()}.$extension", bytes)
            ?.also { deleteCached(source.prefix(id), keepPrefix = prefix) }
    }

    private fun <T> ifColumnExists(otherwise: T, query: () -> T): T = try {
        query()
    } catch (e: BadSqlGrammarException) {
        log.debug("배치도 원본 컬럼을 읽을 수 없어 로컬 파일만 사용합니다", e)
        otherwise
    }

    /** 쓰는 도중의 파일이 서빙되지 않도록 임시 파일에 쓴 뒤 옮긴다. */
    private fun write(name: String, bytes: ByteArray): String? {
        val dir = directory()
        val temp = File(dir, "$name$TEMP_SUFFIX")
        return try {
            dir.mkdirs()
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), File(dir, name).toPath(), StandardCopyOption.ATOMIC_MOVE)
            name
        } catch (e: IOException) {
            log.warn("배치도 이미지를 저장하지 못했습니다: {}", name, e)
            temp.delete()
            null
        }
    }

    private fun directory(): File = File(imageDir).absoluteFile.normalize()

    /** 확장자가 응답의 Content-Type을 정하므로, DB의 이름이 아니라 내용의 서명으로 고른다. */
    private fun extensionOf(bytes: ByteArray): String? =
        SIGNATURES.firstOrNull { (signature, _) ->
            bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it] }
        }?.second

    /** 원본이 든 테이블. 값은 코드에 고정되어 있어 SQL에 그대로 넣는다. */
    private class Source(val table: String, val key: String, val column: String, private val tag: String) {
        fun prefix(id: Long) = "db-$tag$id-"
    }

    companion object {
        private val LOCATION = Source("tb_gate_loc", "loc_id", "loc_file", "loc")
        private val GROUP = Source("tb_gate_grp", "grp_id", "grp_file", "grp")

        private val log = LoggerFactory.getLogger(LocationImageStore::class.java)

        private const val TEMP_SUFFIX = ".tmp"

        /** 확장자를 뺀 UUID 앞에 붙인다. 접두사 없는 UUID 이름은 DB에 원본이 없는 예전 업로드다. */
        const val WEB_PREFIX = "web-"

        private val LOCAL_ONLY_NAME = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(png|jpg|jpeg|gif|bmp)")

        private val SIGNATURES = listOf(
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) to "png",
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) to "jpg",
            "GIF87a".toByteArray() to "gif",
            "GIF89a".toByteArray() to "gif",
            "BM".toByteArray() to "bmp",
        )
    }
}
