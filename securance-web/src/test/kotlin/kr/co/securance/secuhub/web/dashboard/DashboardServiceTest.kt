package kr.co.securance.secuhub.web.dashboard

import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.repository.DashboardLane
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.LaneEventCount
import kr.co.securance.secuhub.domain.repository.LaneFaultCount
import kr.co.securance.secuhub.domain.repository.LanePassageCount
import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Kotlin non-null 파라미터에 [Mockito.any]를 직접 쓰면 NPE가 나는 문제를 우회하는 표준 헬퍼. */
private fun <T> anyKt(): T {
    Mockito.any<T>()
    @Suppress("UNCHECKED_CAST")
    return null as T
}

private data class Lane(
    override val dtlIp: String, override val dtlLaneNo: Int, override val dtlName: String?, override val state: String?,
) : DashboardLane

private data class Faults(
    override val dtlIp: String, override val dtlLaneNo: Int, override val faultType: String,
    override val total: Long, override val resolved: Long,
) : LaneFaultCount

private data class Events(
    override val dtlIp: String, override val dtlLaneNo: Int, override val c01: Long = 0, override val c02: Long = 0,
    override val c03: Long = 0, override val c04: Long = 0, override val c06: Long = 0, override val c07: Long = 0,
    override val c08: Long = 0,
) : LaneEventCount

private data class Passage(
    override val dtlIp: String, override val dtlLaneNo: Int, override val userCount: Long,
    override val inCount: Long, override val outCount: Long,
) : LanePassageCount

class DashboardServiceTest {

    private var now = Instant.parse("2026-12-24T03:00:00Z")
    private val clock = object : Clock() {
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneId.of("Asia/Seoul")
        override fun withZone(zone: ZoneId): Clock = this
    }

    private val details = mock(GateDetailRepository::class.java)
    private val analysis = mock(DataReceiveAnalysisRepository::class.java)
    private val passages = mock(OprStatusRepository::class.java)
    private val service = DashboardService(details, analysis, passages, clock)

    private fun row(edit: DataReceiveAnalysis.() -> Unit = {}) = DataReceiveAnalysis(
        analDate = "202612241105", analTp = "PLM", rcvDate = "202612241105",
        dtlIp = IP, dtlLaneNo = 1, errType = 3, resolveYn = "N",
    ).apply(edit)

    @Test
    fun `입장 퇴장 잔류를 더하고 잔류는 음수가 되지 않는다`() {
        `when`(passages.sumCountsByLane("202612240000", "202612242359"))
            .thenReturn(listOf(Passage(IP, 1, 5, 3, 1), Passage(IP, 2, 9, 1, 8)))

        val summary = service.loadDashboard().summary

        assertEquals(PeopleCount(4, 9), summary.people)
        assertEquals(0, summary.people?.remaining)
        assertEquals(2, PeopleCount(5, 3).remaining)
        assertEquals(14, summary.todayTrafficCount)
    }

    @Test
    fun `읽지 못한 값은 0이 아니라 null이고 나머지는 그대로 보여 준다`() {
        `when`(passages.sumCountsByLane(anyKt(), anyKt())).thenThrow(IllegalStateException("DB"))
        `when`(analysis.findActivities(anyKt(), anyBoolean(), anyKt(), anyKt())).thenThrow(IllegalStateException("DB"))
        `when`(details.findDashboardLanes()).thenReturn(listOf(Lane(IP, 1, "A", "Y")))

        val view = service.loadDashboard()

        assertNull(view.summary.people)
        assertNull(view.summary.todayTrafficCount)
        assertNull(view.activities)
        assertEquals(1, view.summary.onlineGateCount)
        assertNotNull(view.recentErrors)
    }

    @Test
    fun `상태를 모르는 장치는 연결이나 미연결로 세지 않는다`() {
        `when`(details.findDashboardLanes())
            .thenReturn(listOf(Lane(IP, 1, "A", "Y"), Lane(IP, 2, "B", "N"), Lane(IP, 3, "C", null)))

        val summary = service.loadDashboard().summary

        assertEquals(
            listOf<Long?>(3, 1, 1, 1),
            listOf(summary.totalGateCount, summary.onlineGateCount, summary.offlineGateCount, summary.unknownGateCount),
        )
    }

    @Test
    fun `장애 통계는 없는 유형도 0으로 보이고 미해결 건수는 통계와 같다`() {
        `when`(analysis.countFaultsByLane("202612170000"))
            .thenReturn(listOf(Faults(IP, 1, "motor", 3, 1), Faults(IP, 2, "motor", 1, 0), Faults(IP, 1, "power", 2, 2)))

        val view = service.loadDashboard()

        assertEquals(listOf("motor", "comm", "sensor", "power"), view.faultStats?.map { it.code })
        assertEquals(FaultStat("motor", "모터 오류", 4, 1), view.faultStats?.first())
        assertEquals(3, view.summary.unresolvedErrorCount)
    }

    @Test
    fun `이벤트 통계는 유형별로 더한다`() {
        `when`(analysis.countEventsByLane("202612170000"))
            .thenReturn(listOf(Events(IP, 1, c01 = 2, c07 = 1), Events(IP, 2, c01 = 3)))

        val stats = service.loadDashboard().eventStats.orEmpty().associate { it.name to it.count }

        assertEquals(7, stats.size)
        assertEquals(listOf<Long?>(5, 1, 0), listOf(stats["역방향 진입"], stats["화재·비상"], stats["뒤따름"]))
    }

    @Test
    fun `권한 범위가 제한되면 숫자와 목록 모두 그 레인만 본다`() {
        `when`(details.findDashboardLanes()).thenReturn(listOf(Lane(IP, 1, "A", "Y"), Lane(IP, 2, "B", "N")))
        `when`(passages.sumCountsByLane(anyKt(), anyKt())).thenReturn(listOf(Passage(IP, 1, 1, 1, 0), Passage(IP, 2, 9, 9, 9)))
        `when`(analysis.countFaultsByLane(anyKt())).thenReturn(listOf(Faults(IP, 1, "motor", 1, 0), Faults(IP, 2, "motor", 7, 0)))
        `when`(analysis.countEventsByLane(anyKt())).thenReturn(listOf(Events(IP, 1, c02 = 1), Events(IP, 2, c02 = 7)))

        val view = service.loadDashboard(setOf(IP to 1))

        assertEquals(1, view.summary.totalGateCount)
        assertEquals(PeopleCount(1, 0), view.summary.people)
        assertEquals(1, view.summary.unresolvedErrorCount)
        assertEquals(1, view.eventStats?.sumOf { it.count })
        verify(analysis).findOpenFaults(eqKt("202612170000"), Mockito.eq(true), eqKt(listOf("$IP/1")), anyKt())
        verify(analysis).findActivities(eqKt("202612170000"), Mockito.eq(true), eqKt(listOf("$IP/1")), anyKt())
    }

    @Test
    fun `접근할 수 있는 레인이 없으면 목록을 조회하지 않는다`() {
        val view = service.loadDashboard(emptySet())

        assertEquals(emptyList(), view.activities)
        verify(analysis, times(0)).findActivities(anyKt(), anyBoolean(), anyKt(), anyKt())
    }

    @Test
    fun `목록은 장치명과 유형과 해결 여부를 담는다`() {
        `when`(details.findDashboardLanes()).thenReturn(listOf(Lane(IP, 1, "정문 1", "Y")))
        `when`(analysis.findActivities(anyKt(), anyBoolean(), anyKt(), anyKt())).thenReturn(
            listOf(
                row { descGateStatus07 = "FIRE ALARM"; resolveYn = "Y" },
                row { analDataObjectCode = "4E" },
                row { errType = 0; descGateStatus01 = "BACK RUSH"; descGateStatus02 = "TAILING"; dtlLaneNo = 5 },
            ),
        )

        val (fire, power, event) = service.loadDashboard().activities.orEmpty()

        assertEquals(ActivityRow("*.*.0.1", 1, "정문 1", "2026-12-24 11:05", false, "화재·비상", "화재·비상", true, true), fire)
        assertEquals("전원·기타" to false, power.typeName to power.resolved)
        assertEquals(Triple(false, "역방향 진입, 뒤따름", ""), Triple(event.fault, event.typeName, event.deviceName))
    }

    @Test
    fun `장치 목록에 없는 장치는 분석 행에 남은 이름을 쓴다`() {
        // 분석을 끈 장치는 장치 목록에 없지만 남은 장애는 보인다. 팝업과 같은 이름이 나와야 한다.
        `when`(details.findDashboardLanes()).thenReturn(emptyList())
        `when`(analysis.findOpenFaults(anyKt(), anyBoolean(), anyKt(), anyKt()))
            .thenReturn(listOf(row { descGateName = " 후문 2 " }))

        assertEquals("후문 2", service.loadDashboard().recentErrors?.single()?.deviceName)
    }

    @Test
    fun `장애 유형은 전원 모터 통신 센서 순으로 판정한다`() {
        val motor = row { descGateStatus07 = "FIRE ALARM"; descGateStatus10 = "MAIN MOTOR ERROR" }

        assertEquals(FaultType.MOTOR, FaultType.of(motor))
        assertEquals(FaultType.POWER, FaultType.of(motor.apply { analDataObjectCode = "4E" }))
        assertEquals(FaultType.MOTOR, FaultType.of(row { descGateStatus11 = "slave motor error"; descGateStatus09 = "X" }))
        assertEquals(FaultType.COMM, FaultType.of(row { descGateStatus09 = "SUB BOARD COMMUNICATION ERROR" }))
        assertEquals(FaultType.SENSOR, FaultType.of(row { descOperation01 = "S01" }))
        assertEquals("S01, S09", FaultType.describe(row { descOperation01 = "S01"; descSafety01 = "S09" }))
    }

    @Test
    fun `화재와 비상은 장애가 아니라 경보이며 이벤트 하나로 합친다`() {
        val fire = row { descGateStatus07 = "FIRE ALARM" }
        val emergency = row { descGateStatus12 = "EMERGENCY" }
        val both = row { descGateStatus07 = "FIRE ALARM"; descGateStatus12 = "EMERGENCY" }

        listOf(fire, emergency, both).forEach {
            assertEquals(false to true, FaultType.isFault(it) to FaultType.isAlarm(it))
            assertEquals(listOf(EventType.FIRE), EventType.of(it))
        }
    }

    @Test
    fun `화재 비상 경보는 장애 건수 없이 배너를 위험으로 올린다`() {
        `when`(details.findDashboardLanes()).thenReturn(listOf(Lane(IP, 1, "A", "Y"), Lane(IP, 2, "B", "Y")))
        `when`(analysis.findAlarmLanes(anyKt())).thenReturn(listOf(arrayOf<Any>(IP, 1), arrayOf<Any>(IP, 2)))

        val view = service.loadDashboard(setOf(IP to 1))

        assertEquals(1L to 0L, view.summary.alarmLaneCount to view.summary.unresolvedErrorCount)
        assertEquals(BannerLevel.CRIT, view.banner.level)
        assertEquals("화재·비상 1개 레인", view.banner.detail)
        // 화재·비상은 장애가 아니므로 제목에 "장애"를 쓰지 않는다.
        assertEquals("■ 화재·비상", view.banner.label)
    }

    @Test
    fun `설명 컬럼이 NULL인 행이 있어도 유형을 판정한다`() {
        val row = row()
        // 스키마는 NULL을 허용한다. JPA처럼 필드에 직접 null을 넣어 재현한다.
        DataReceiveAnalysis::class.java.declaredFields.filter { it.name.startsWith("desc") && it.type == String::class.java }
            .forEach { it.isAccessible = true; it.set(row, null) }

        assertEquals(FaultType.SENSOR, FaultType.of(row))
        assertEquals("센서 오류", FaultType.describe(row))
        assertEquals(emptyList(), EventType.of(row))
    }

    @Test
    fun `배너는 장애 미연결 정상 순으로 정하고 모르면 정상이라고 하지 않는다`() {
        fun level(lanes: List<DashboardLane>?, faults: List<LaneFaultCount>?): BannerLevel {
            val details = mock(GateDetailRepository::class.java)
            val analysis = mock(DataReceiveAnalysisRepository::class.java)
            if (lanes == null) `when`(details.findDashboardLanes()).thenThrow(IllegalStateException("DB"))
            else `when`(details.findDashboardLanes()).thenReturn(lanes)
            if (faults == null) `when`(analysis.countFaultsByLane(anyKt())).thenThrow(IllegalStateException("DB"))
            else `when`(analysis.countFaultsByLane(anyKt())).thenReturn(faults)
            return DashboardService(details, analysis, passages, clock).loadDashboard().banner.level
        }
        val online = listOf(Lane(IP, 1, "A", "Y"))
        val open = listOf(Faults(IP, 1, "motor", 1, 0))

        assertEquals(BannerLevel.OK, level(online, listOf(Faults(IP, 1, "motor", 1, 1))))
        assertEquals(BannerLevel.WARN, level(listOf(Lane(IP, 1, "A", "N")), emptyList()))
        assertEquals(BannerLevel.WARN, level(listOf(Lane(IP, 1, "A", null)), emptyList()))
        assertEquals(BannerLevel.CRIT, level(listOf(Lane(IP, 1, "A", "N")), open))
        assertEquals(BannerLevel.CRIT, level(null, open))
        assertEquals(BannerLevel.UNKNOWN, level(online, null))
        assertEquals(BannerLevel.UNKNOWN, level(null, emptyList()))
        assertEquals(BannerLevel.UNKNOWN, level(emptyList(), emptyList()))
    }

    @Test
    fun `여러 사용자가 동시에 봐도 집계는 유효 시간 동안 한 번만 읽는다`() {
        service.loadDashboard()
        service.loadDashboard(setOf(IP to 1))
        verify(analysis, times(1)).countFaultsByLane(anyKt())
        verify(details, times(1)).findDashboardLanes()

        // 다음 push(5초 뒤)는 새로 읽어야 한다 — 늦으면 화재 팝업이 떴는데 배너는 "정상"으로 남는다.
        now += Duration.ofSeconds(5)
        service.loadDashboard()
        verify(analysis, times(2)).countFaultsByLane(anyKt())
        // 배너에 쓰지 않는 이벤트 통계는 30초마다 읽는다.
        verify(analysis, times(1)).countEventsByLane(anyKt())
        now += Duration.ofSeconds(25)
        service.loadDashboard()
        verify(analysis, times(2)).countEventsByLane(anyKt())
    }

    private fun <T> eqKt(value: T): T {
        Mockito.eq(value)
        return value
    }

    private companion object {
        const val IP = "192.168.0.1"
    }
}
