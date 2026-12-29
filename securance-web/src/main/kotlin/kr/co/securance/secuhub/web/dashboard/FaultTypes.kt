package kr.co.securance.secuhub.web.dashboard

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis

/**
 * 엔티티는 설명 컬럼을 non-null로 매핑했지만 `V1__init_schema.sql`로 만든 DB는 NULL을 허용하고, 다른
 * 프로그램이 넣은 행에는 NULL이 있을 수 있다. 그대로 쓰면 그 행 하나 때문에 화면 전체가 500이 된다.
 */
internal fun textOf(value: String?): String = value?.trim().orEmpty()

/** 장애 유형. 선언 순서가 화면 표시 순서다. */
enum class FaultType(val code: String, val label: String) {
    MOTOR("motor", "모터 오류"),
    COMM("comm", "통신 오류"),
    SENSOR("sensor", "센서 오류"),
    POWER("power", "전원·기타"),
    ;

    companion object {
        private const val POWER_OFF_OBJECT_CODE = "4E"

        /** `DataReceiveAnalysisRepository.countFaultsByLane`의 분류식과 같은 우선순위를 유지해야 한다. */
        fun of(row: DataReceiveAnalysis): FaultType = when {
            textOf(row.analDataObjectCode) == POWER_OFF_OBJECT_CODE -> POWER
            textOf(row.descGateStatus10).contains("MOTOR", ignoreCase = true) ||
                textOf(row.descGateStatus11).contains("MOTOR", ignoreCase = true) -> MOTOR
            textOf(row.descGateStatus09).contains("COMMUNICATION", ignoreCase = true) -> COMM
            else -> SENSOR
        }

        /** 표시할 장애가 있는 행인지. `err_type`은 정상 상태에서도 3일 수 있어 그것만으로 판단하지 않는다. */
        fun isFault(row: DataReceiveAnalysis): Boolean =
            row.errType == 3 &&
                (textOf(row.analDataObjectCode) == POWER_OFF_OBJECT_CODE || row.hasErrorEvent)

        /** 화재·비상 경보가 있는 행인지. 장애가 아니라 이벤트지만 운영자가 해제해야 끝난다. */
        fun isAlarm(row: DataReceiveAnalysis): Boolean =
            row.errType == 3 &&
                (textOf(row.descGateStatus07).isNotEmpty() || textOf(row.descGateStatus12).isNotEmpty())

        /** 장애 내용. 장비가 남긴 설명을 모두 이어 붙이고, 없으면 유형 이름을 쓴다. */
        fun describe(row: DataReceiveAnalysis): String {
            val type = of(row)
            if (type == POWER) return "게이트 전원이 꺼졌거나 알 수 없는 오류입니다."
            val details = listOf(
                row.descGateStatus07, row.descGateStatus12, row.descGateStatus10, row.descGateStatus11, row.descGateStatus09,
                row.descOperation01, row.descOperation02, row.descOperation03, row.descOperation04,
                row.descOperation05, row.descOperation06, row.descOperation07, row.descOperation08,
                row.descSafety01, row.descSafety02, row.descSafety03, row.descSafety04,
            ).map(::textOf).filter { it.isNotEmpty() }
            return details.joinToString(", ").ifEmpty { type.label }
        }
    }
}

/** 이벤트 유형. `code`는 `desc_gate_statusNN`의 번호이며 일반 OPEN/CLOSE(05)는 넣지 않는다. */
enum class EventType(val code: String, val label: String, val text: (DataReceiveAnalysis) -> String) {
    BACK_RUSH("01", "역방향 진입", { it.descGateStatus01 }),
    TAILING("02", "뒤따름", { it.descGateStatus02 }),
    LONG_STAY("03", "장시간 대기", { it.descGateStatus03 }),
    ANTI_PASS("04", "ANTI-PASS", { it.descGateStatus04 }),
    REMOCON("06", "REMOCON", { it.descGateStatus06 }),
    FIRE("07", "화재·비상", { alarmText(it) }),
    POWER_RESET("08", "전원 리셋", { it.descGateStatus08 }),
    ;

    companion object {
        fun of(row: DataReceiveAnalysis): List<EventType> = entries.filter { textOf(it.text(row)).isNotEmpty() }
    }
}

/** 화재(07)·비상(12) 설명을 합친다. 둘 다 없으면 빈 문자열이다. */
internal fun alarmText(row: DataReceiveAnalysis): String =
    listOf(row.descGateStatus07, row.descGateStatus12).map(::textOf).filter { it.isNotEmpty() }.joinToString(", ")
