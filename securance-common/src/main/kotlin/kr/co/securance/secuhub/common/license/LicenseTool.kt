package kr.co.securance.secuhub.common.license

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPairGenerator

private const val USAGE = """사용법:
  keygen <개인키 .lic> <공개키 .lic>
  issue  <개인키 .lic> <라이선스 .lic> <접속 수> <사용처>"""

/**
 * 다른 계정이 개인 키를 읽지 못하게, 빈 파일의 권한을 좁힌 뒤에 내용을 쓴다.
 * 새로 만드는 폴더도 POSIX에서는 소유자 전용으로 만든다.
 */
private fun writeOwnerOnly(file: Path, content: String) {
    val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
    if (posix) {
        Files.createDirectories(file.parent, permissions("rwx------"))
        Files.createFile(file, permissions("rw-------"))
    } else {
        Files.createDirectories(file.parent)
        Files.createFile(file)
        // 윈도우는 상위 폴더의 ACL을 물려받으므로, 소유자 항목 하나로 바꿔 상속분을 없앤다.
        val view = Files.getFileAttributeView(file, AclFileAttributeView::class.java)
        view.acl = listOf(
            AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(view.owner)
                .setPermissions(AclEntryPermission.entries.toSet())
                .build(),
        )
    }
    Files.writeString(file, content)
}

private fun permissions(value: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(value))

/**
 * 공급사가 쓰는 발급 도구(`./gradlew :securance-common:license --args="..."`). 개인 키는 저장소나
 * 고객 서버에 두지 않는다.
 */
fun main(args: Array<String>) {
    when {
        args.size == 3 && args[0] == "keygen" -> {
            val privateFile = Path.of(args[1])
            // 덮어쓰면 이미 발급한 라이선스를 다시 만들 수 없게 된다.
            require(!Files.exists(privateFile)) { "이미 있는 개인 키는 덮어쓰지 않습니다: $privateFile" }
            val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            writeOwnerOnly(privateFile.toAbsolutePath(), LicenseCodec.encode(keys.private) + "\n")
            val publicFile = Path.of(args[2]).toAbsolutePath()
            Files.createDirectories(publicFile.parent)
            Files.writeString(publicFile, LicenseCodec.encode(keys.public) + "\n")
            println("개인 키: $privateFile (안전한 곳에 보관)\n공개 키: ${args[2]} (이 값을 넣고 다시 빌드)")
        }
        args.size == 5 && args[0] == "issue" -> {
            val key = LicenseCodec.privateKey(Files.readString(Path.of(args[1])))
            Files.writeString(Path.of(args[2]), LicenseCodec.issue(License(args[4], args[3].toInt()), key))
            println("라이선스를 만들었습니다: ${args[2]} (접속 ${args[3]})")
        }
        else -> println(USAGE)
    }
}
