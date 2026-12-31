package kr.co.securance.secuhub.web.schedule

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.domain.entity.DataSend
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.entity.GateTimeZone
import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.GateTimeZoneRepository
import kr.co.securance.secuhub.server.control.GateLastModeLookup
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.slf4j.LoggerFactory
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 행 값은 테스트 DB의 실제 행이다. 저장된 16진 값의 ID가 DB ID와 어긋나 있었다. */
class TimeZoneDefinitionTest {
    private val week = "monday,tuesday,wednesday,thursday,friday"
    private val shiftedHex = "00-03-10-10-10-30-7C-00-11-30-13-00-7C-00-00-00-00-00-00-00-00-00-00-00-00-00"
    private val correctHex = "0004101010307C00113013007C00000000000000000000000000"

    private fun row(id: Long = 4, hex: String = shiftedHex, from: String = "10:10", to: String = "10:30", days: String = week) =
        GateTimeZone(
            timezoneId = id, timezoneName = "스케줄", timezoneHexData = hex,
            timezoneFr1 = from, timezoneTo1 = to, timezoneDay1 = days,
            timezoneFr2 = "11:30", timezoneTo2 = "13:00", timezoneDay2 = week,
            timezoneFr3 = "00:00", timezoneTo3 = "00:00", timezoneDay3 = "",
        )

    private val timeZones = mock(GateTimeZoneRepository::class.java)
    private val details = mock(GateDetailRepository::class.java)
    private val sends = mock(DataSendRepository::class.java)
    private val location = GateLocation(locId = 7L, locName = "본관")
    private val gate = GateDetail(
        dtlId = 42L, location = location, group = GateGroup(grpId = 5L, location = location, grpName = "1층"),
        dtlIp = "192.168.0.1", dtlLaneNo = 1, dtlType = 1,
    )
    private val service = TimeZoneService(timeZones, details, sends, scopeProviderOf())
    private val applyService =
        ScheduleApplyService(details, sends, scopeProviderOf(), mock(GateLastModeLookup::class.java), timeZones)

    private fun saved(): List<DataSend> {
        @Suppress("UNCHECKED_CAST")
        val captor = ArgumentCaptor.forClass(List::class.java) as ArgumentCaptor<List<DataSend>>
        verify(sends).saveAll(captor.capture())
        return captor.value
    }

    @Test
    fun `정의는 저장된 16진 값이 아니라 DB ID와 시각 컬럼으로 만든다`() {
        assertEquals(correctHex, HexCodec.toHex(TimeZoneDefinition.dataOf(row())))
        assertFalse(TimeZoneDefinition.matchesSent(row()))
        assertTrue(TimeZoneDefinition.matchesSent(row(hex = correctHex)))
    }

    @Test
    fun `요일이 없는 구간의 시각은 비교하지 않는다`() {
        val hex = correctHex.substring(0, 28) + "090010000000" + correctHex.substring(40)
        assertTrue(TimeZoneDefinition.matchesSent(row(hex = hex)))
    }

    @Test
    fun `보낼 수 없는 값은 거절한다`() {
        for (bad in listOf(row(from = "8시"), row(to = "24:00"), row(from = ""), row(days = "monday,월요일"), row(id = 1025))) {
            assertFailsWith<IllegalStateException> { TimeZoneDefinition.dataOf(bad) }
            assertFalse(TimeZoneDefinition.matchesSent(bad))
        }
    }

    private fun token(vararg rows: GateTimeZone) = service.staleToken(rows.toList())

    /** [block]이 남긴 타임존 변경 기록. */
    private fun auditOf(block: () -> Unit): List<String> {
        val logger = LoggerFactory.getLogger(TimeZoneService::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.detachAppender(appender)
        }
        return appender.list.map { it.formattedMessage }.filter { it.startsWith("[타임존변경]") }
    }

    @Test
    fun `확인한 뒤 바뀐 미전송 타임존은 보내지 않는다`() {
        `when`(details.findByUseYnTrueOrderByDtlIp()).thenReturn(listOf(gate))
        for (confirmed in listOf("", token(row()))) {
            `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row(from = "02:00")))
            val error = assertFailsWith<IllegalStateException> { service.syncAll("tester", confirmed) }
            assertContains(error.message.orEmpty(), "다시")
        }
        verify(sends, never()).saveAll(anyList<DataSend>())
    }

    @Test
    fun `전송한 값과 같은 타임존만 있으면 확인값 없이 동기화한다`() {
        `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row(hex = correctHex)))
        `when`(details.findByUseYnTrueOrderByDtlIp()).thenReturn(listOf(gate))

        assertEquals("", token(row(hex = correctHex)))
        assertEquals(1, service.syncAll("tester", ""))
    }

    @Test
    fun `수정과 삭제와 동기화는 누가 했는지 기록한다`() {
        `when`(timeZones.findForUpdate(4)).thenReturn(row(hex = correctHex))
        `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row(hex = correctHex)))
        `when`(details.findByUseYnTrueOrderByDtlIp()).thenReturn(listOf(gate))

        val lines = auditOf {
            service.update(4, form().apply { timezoneName = "야\n간\u2028가\u2029짜\u0085임" }, "admin", send = false)
            service.delete(4, "admin")
            service.syncAll("tester", "")
        }

        assertEquals(3, lines.size, lines.toString())
        assertTrue(lines[0].contains("수정") && lines[0].contains("작업자=admin") && lines[0].contains("전송=N"), lines[0])
        assertTrue(lines[0].contains("이름=야_간_가_짜_임"), lines[0])
        assertTrue(lines[1].contains("삭제") && lines[1].contains("ID=4"), lines[1])
        assertTrue(lines[2].contains("동기화") && lines[2].contains("작업자=tester"), lines[2])
    }

    private fun form() = TimeZoneForm(
        timezoneName = "야간", slot1 = TimeZoneSlotForm(fromHour = 20, toHour = 22, monday = true),
    )

    @Test
    fun `전송 없이 등록하면 게이트에 보내지 않고 미전송으로 남긴다`() {
        `when`(timeZones.saveAndFlush(any(GateTimeZone::class.java)))
            .thenReturn(GateTimeZone(timezoneId = 9, timezoneName = "야간", timezoneHexData = ""))

        val created = service.create(form(), "admin", send = false)

        assertEquals("20:00", created.timezoneFr1)
        assertFalse(TimeZoneDefinition.matchesSent(created))
        verifyNoInteractions(sends)
    }

    @Test
    fun `전송 없이 수정하면 마지막으로 보낸 값을 남겨 다시 동기화하게 한다`() {
        val existing = row(hex = correctHex)
        `when`(timeZones.findForUpdate(4)).thenReturn(existing)

        service.update(4, form(), "admin", send = false)

        assertEquals("20:00", existing.timezoneFr1)
        assertEquals(correctHex, existing.timezoneHexData)
        assertFalse(TimeZoneDefinition.matchesSent(existing))
        verifyNoInteractions(sends)
    }

    @Test
    fun `동기화는 다시 만든 정의를 보내고 저장값을 맞춘다`() {
        `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row()))
        `when`(timeZones.updateSentHex(4, correctHex, shiftedHex)).thenReturn(1)
        `when`(details.findByUseYnTrueOrderByDtlIp()).thenReturn(listOf(gate))

        assertEquals(1, service.syncAll("tester", token(row())))

        assertEquals(correctHex, saved().single().sndRaw.substring(54, 54 + correctHex.length))
        verify(timeZones).updateSentHex(4, correctHex, shiftedHex)
    }

    @Test
    fun `동기화하는 동안 다른 곳에서 고친 타임존이 있으면 되돌린다`() {
        `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row()))
        `when`(details.findByUseYnTrueOrderByDtlIp()).thenReturn(listOf(gate))
        val error = assertFailsWith<IllegalStateException> { service.syncAll("tester", token(row())) }
        assertContains(error.message.orEmpty(), "수정되었습니다")
    }

    @Test
    fun `보낼 게이트가 없으면 저장값을 바로잡지 않는다`() {
        `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row()))
        assertFailsWith<IllegalStateException> { service.syncAll("tester", token(row())) }
        verify(timeZones, never()).updateSentHex(4, correctHex, shiftedHex)
    }

    @Test
    fun `잘못된 행이 하나라도 있으면 아무것도 보내지 않는다`() {
        `when`(timeZones.findByUseYnTrueOrderByTimezoneIdDesc()).thenReturn(listOf(row(), row(id = 5, from = "8시")))
        assertFailsWith<IllegalStateException> { service.syncAll("tester", token(row())) }
        verify(sends, never()).saveAll(anyList<DataSend>())
    }

    @Test
    fun `장비에 다른 정의가 있을 수 있는 타임존은 적용하지 않는다`() {
        `when`(details.findByIdAndUseYnTrueWithActiveParents(42L)).thenReturn(gate)
        `when`(timeZones.findById(4L)).thenReturn(Optional.of(row()))

        val error = assertFailsWith<IllegalStateException> {
            applyService.applyMode(ScheduleApplyForm(dtlId = 42L, userMode = "CC", userTimezoneId = 4L), "tester")
        }
        assertContains(error.message.orEmpty(), "동기화")
        verify(sends, never()).saveAll(anyList<DataSend>())
    }

    @Test
    fun `아직 보내지 않았거나 구간이 없는 타임존은 적용하지 않는다`() {
        `when`(details.findByIdAndUseYnTrueWithActiveParents(42L)).thenReturn(gate)
        // GateControl·SecurePro가 저장만 하고 전송을 미룬 새 타임존의 저장값
        val unsent = "00-04" + "-00".repeat(24)
        val empty = row(hex = unsent, days = "").apply { timezoneDay2 = "" }
        for ((tz, expected) in listOf(row(hex = unsent) to "아직 장비에 보내지 않았거나", empty to "구간이 없습니다")) {
            `when`(timeZones.findById(4L)).thenReturn(Optional.of(tz))
            val error = assertFailsWith<IllegalStateException> {
                applyService.applyMode(ScheduleApplyForm(dtlId = 42L, userMode = "CC", userTimezoneId = 4L), "tester")
            }
            assertContains(error.message.orEmpty(), expected)
        }
        verify(sends, never()).saveAll(anyList<DataSend>())
    }

    @Test
    fun `동기화된 타임존은 DB ID로 참조한다`() {
        `when`(details.findByIdAndUseYnTrueWithActiveParents(42L)).thenReturn(gate)
        `when`(timeZones.findById(4L)).thenReturn(Optional.of(row(hex = correctHex)))

        applyService.applyMode(ScheduleApplyForm(dtlId = 42L, userMode = "OP", userTimezoneId = 4L), "tester")

        val packet = HexCodec.fromHex(saved().single().sndRaw)
        assertEquals(listOf(5, 0, 4), packet.slice(30..32).map { it.toInt() })
    }
}
