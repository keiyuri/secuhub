package kr.co.securance.secuhub.web.common

import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 화면과 엑셀에 보이는 값의 형식. 같은 DB를 보는 GateControl·SecurePro 화면과 값을 나란히 대조할 수 있도록
 * 목록의 일시는 `yyyy-MM-dd HH:mm`, 건수는 천 단위 쉼표, 읽지 못한 값은 `—`로 맞춘다.
 */
object DisplayFormat {
    private val MINUTES: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val DB_DATE = Regex("""(\d{4})(\d{2})(\d{2})(?:(\d{2})(\d{2})(\d{2})?)?""")

    /** DB의 `yyyyMMdd[HHmm[ss]]` 문자열을 분까지 보여 준다. 형식이 다르면 틀린 값을 만들지 않도록 그대로 둔다. */
    fun dateTime(value: String?): String = format(value, withSeconds = false)

    fun dateTime(value: LocalDateTime?): String = value?.format(MINUTES).orEmpty()

    /** 같은 분에 여러 건이 생겨 순서를 알아야 하는 목록(명령 이력, 장치 원시 로그)에만 쓴다. */
    fun dateTimeSeconds(value: String?): String = format(value, withSeconds = true)

    fun dateTimeSeconds(value: LocalDateTime?): String = value?.format(SECONDS).orEmpty()

    private fun format(value: String?, withSeconds: Boolean): String {
        val (year, month, day, hour, minute, second) = DB_DATE.matchEntire(value.orEmpty())?.destructured ?: return value.orEmpty()
        val date = "$year-$month-$day"
        return when {
            hour.isEmpty() -> date
            withSeconds && second.isNotEmpty() -> "$date $hour:$minute:$second"
            else -> "$date $hour:$minute"
        }
    }

    // 서버의 언어 설정에 따라 구분 기호가 바뀌지 않게 고정한다.
    fun count(value: Number?): String = value?.let { "%,d".format(Locale.ROOT, it.toLong()) } ?: "—"

    /** `anal_tp`의 이름. 조회 조건의 선택 항목과 같아야 고른 것과 나온 것을 맞춰 볼 수 있다. */
    fun analType(code: String): String = when (code) {
        "NOR" -> "정상"
        "EVT" -> "이벤트"
        "PLM" -> "문제"
        "STA" -> "상태"
        "ERR" -> "파싱오류"
        else -> code
    }

    fun sent(code: String): String = when (code) {
        "Y" -> "전송됨"
        "N" -> "대기"
        else -> code
    }

    /** 정상·이벤트 행도 `resolve_yn`이 N이다. 해결할 것이 없는 행을 "미해결"로 보이지 않게 한다. */
    fun resolved(code: String, fault: Boolean): String = when {
        code == "Y" -> "해결"
        fault -> "미해결"
        else -> "-"
    }
}

/** 템플릿에서 `${@displayFormat.dateTime(...)}`처럼 쓴다. */
@Component("displayFormat")
class DisplayFormatUtil {
    fun dateTime(value: String?): String = DisplayFormat.dateTime(value)
    fun dateTimeSeconds(value: String?): String = DisplayFormat.dateTimeSeconds(value)
    fun dateTimeSeconds(value: LocalDateTime?): String = DisplayFormat.dateTimeSeconds(value)
    fun count(value: Number?): String = DisplayFormat.count(value)
    fun analType(code: String): String = DisplayFormat.analType(code)
    fun sent(code: String): String = DisplayFormat.sent(code)
}
