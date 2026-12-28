package kr.co.securance.secuhub.web.gate

import java.security.MessageDigest

/** H2에는 MariaDB의 `MD5()`가 없어 시험 스키마에서 별칭으로 등록한다. */
object TestSqlFunctions {
    @JvmStatic
    fun md5(bytes: ByteArray?): String? =
        bytes?.let { MessageDigest.getInstance("MD5").digest(it).joinToString("") { b -> "%02x".format(b) } }
}
