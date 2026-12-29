package kr.co.securance.secuhub.web.dashboard

/** 대시보드 요약 지표. 읽지 못한 값은 0이 아니라 null이며 화면에는 "—"로 나온다. */
data class DashboardSummary(
    val onlineGateCount: Long?,
    val offlineGateCount: Long?,
    val unresolvedErrorCount: Long?,
    val todayTrafficCount: Long?,
    val totalGateCount: Long? = null,
    /** 상태 행이 없어 연결 여부를 모르는 장치 수. */
    val unknownGateCount: Long? = null,
    val people: PeopleCount? = null,
    /** 화재·비상 경보 중인 레인 수. 장애 건수와 따로 센다. */
    val alarmLaneCount: Long? = 0,
)

/** 오늘 입장·퇴장 인원. */
data class PeopleCount(val inCount: Long, val outCount: Long) {
    /** 퇴장만 집계되는 출입구가 있으면 음수가 될 수 있어 0에서 자른다. */
    val remaining: Long get() = maxOf(inCount - outCount, 0)
}

/** 색을 구분하기 어려워도 읽을 수 있도록 기호와 글자를 함께 쓴다. */
enum class BannerLevel(val symbol: String, val label: String) {
    OK("●", "정상"),
    WARN("▲", "주의"),
    CRIT("■", "장애"),
    UNKNOWN("◌", "확인 불가"),
}

data class DashboardBanner(val level: BannerLevel, val detail: String, val title: String = level.label) {
    val label: String get() = "${level.symbol} $title"
}

/** 장애 유형 1개의 최근 7일 건수. */
data class FaultStat(val code: String, val name: String, val total: Long, val resolved: Long) {
    val unresolved: Long get() = total - resolved
}

/** 이벤트 유형 1개의 최근 7일 건수. */
data class EventStat(val code: String, val name: String, val count: Long)

/** 장애 또는 이벤트 1건. [dtlIp]는 가린 값이며, 화면은 [deviceName]이 비어 있을 때 보여 준다. */
data class ActivityRow(
    val dtlIp: String,
    val dtlLaneNo: Int,
    val deviceName: String,
    val occurredAt: String,
    val fault: Boolean,
    val typeName: String,
    val description: String,
    val resolved: Boolean,
    /** 화재·비상 이벤트. 장애가 아니어도 해제 여부를 보여 준다. */
    val alarm: Boolean = false,
)

/** 화면 1회 렌더링과 실시간 push 1회에 쓰는 값. 읽지 못한 부분은 null이다. */
data class DashboardView(
    val summary: DashboardSummary,
    val recentErrors: List<ActivityRow>?,
    val banner: DashboardBanner = DashboardBanner(BannerLevel.UNKNOWN, ""),
    val faultStats: List<FaultStat>? = null,
    val eventStats: List<EventStat>? = null,
    val activities: List<ActivityRow>? = null,
)
