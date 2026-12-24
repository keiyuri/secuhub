package kr.co.securance.secuhub.web.schedule

import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.domain.entity.GateTimeZone
import kr.co.securance.secuhub.protocol.TimeZoneCommandBuilder

/**
 * 장비로 보내는 타임존 정의(26바이트).
 *
 * `timezone_hex_data`는 원본 클라이언트가 만든 행에서 ID·시각 컬럼과 어긋나 있다(테스트 DB 10행 중 9행). 그대로 보내면
 * 장비에는 다른 번호로 등록되는데 예약 적용은 DB ID를 참조하므로, 고른 것과 다른 스케줄이 걸린다. 그래서 항상 화면에
 * 보이는 컬럼과 DB ID로 다시 만들고, `timezone_hex_data`는 마지막으로 전송 등록한 정의로만 본다. 컬럼과 다르면 아직
 * 보내지 않았거나(원본 클라이언트는 저장만 하고 전송을 미룰 수 있다) 장비에 다른 정의가 가 있다는 뜻이다.
 */
internal object TimeZoneDefinition {
    private const val PERIOD_LENGTH = 6
    private val TIME = Regex("""([01]\d|2[0-3]):[0-5]\d(:[0-5]\d)?""")

    /** 컬럼 값으로 정의를 만든다. 보낼 수 없는 값이면 [IllegalStateException]. */
    fun dataOf(tz: GateTimeZone): ByteArray {
        val id = requireNotNull(tz.timezoneId)
        check(id in 1..TimeZoneCommandBuilder.MAX_TIMEZONE_ID) {
            "타임존 $id: 장비가 받는 ID는 1~${TimeZoneCommandBuilder.MAX_TIMEZONE_ID}입니다."
        }
        val slots = listOf(
            Triple(tz.timezoneFr1, tz.timezoneTo1, tz.timezoneDay1),
            Triple(tz.timezoneFr2, tz.timezoneTo2, tz.timezoneDay2),
            Triple(tz.timezoneFr3, tz.timezoneTo3, tz.timezoneDay3),
            Triple(tz.timezoneFr4, tz.timezoneTo4, tz.timezoneDay4),
        ).mapIndexed { index, (from, to, days) ->
            val names = days.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            // 요일이 없으면 쓰지 않는 구간이다.
            if (names.isEmpty()) return@mapIndexed TimeZoneSlotForm().toBuilderSlot()
            val form = TimeZoneSlotForm.of(from?.trim(), to?.trim(), days)
            // 모르는 요일·시각을 0으로 보내면 화면과 다른 시간에 동작한다.
            check(form.dayKeys().size == names.size && TIME.matches(from.orEmpty().trim()) && TIME.matches(to.orEmpty().trim())) {
                "타임존 $id: 구간 ${index + 1}의 시각 또는 요일이 올바르지 않습니다."
            }
            form.toBuilderSlot()
        }
        return TimeZoneCommandBuilder.buildTimezoneHexData(id.toInt(), slots)
    }

    /** 요일을 고른 구간이 없는지. 원본 클라이언트가 아직 보내지 않은 새 타임존도 이 모양이라, 보냈는지 구분할 수 없다. */
    fun isEmpty(tz: GateTimeZone): Boolean = dataOf(tz).drop(2).all { it == 0.toByte() }

    /** 저장된 16진 값이 화면에 보이는 값과 같은지. 다르면 동기화하기 전에는 예약에 쓸 수 없다. */
    fun matchesSent(tz: GateTimeZone): Boolean {
        val sent = runCatching { HexCodec.fromHex(tz.timezoneHexData) }.getOrNull() ?: return false
        val data = runCatching { dataOf(tz) }.getOrNull() ?: return false
        if (sent.size != data.size) return false
        // 원본 클라이언트는 요일을 고르지 않은 구간에도 시각을 넣는다. 동작하지 않는 구간이라 비교에서 뺀다.
        for (at in 2 until sent.size step PERIOD_LENGTH) {
            if (sent[at + 4] == 0.toByte() && sent[at + 5] == 0.toByte()) sent.fill(0, at, at + PERIOD_LENGTH)
        }
        return sent.contentEquals(data)
    }
}
