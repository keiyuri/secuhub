package kr.co.securance.secuhub

import kr.co.securance.secuhub.domain.entity.GateTimeZone
import kr.co.securance.secuhub.domain.repository.GateTimeZoneRepository
import kr.co.securance.secuhub.web.schedule.TimeZoneForm
import kr.co.securance.secuhub.web.schedule.TimeZoneService
import kr.co.securance.secuhub.web.schedule.TimeZoneSlotForm
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import kotlin.concurrent.thread
import kotlin.test.assertEquals

/** 전송 없는 저장이 그 사이에 끝난 동기화의 "보낸 값"을 이전 값으로 되돌리면 안 된다. */
@SpringBootTest(
    properties = [
        "spring.datasource.url=jdbc:h2:mem:timezone-concurrent;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "securance.db-check.enabled=false",
        "securance.server.port=0",
        "securance.clients.file=build/test-clients/timezone-concurrent.ctlg",
    ],
)
class TimeZoneConcurrentSaveTest {
    @Autowired lateinit var service: TimeZoneService
    @Autowired lateinit var timeZones: GateTimeZoneRepository
    @Autowired lateinit var transactions: PlatformTransactionManager

    @Test
    fun `읽은 뒤에 동기화된 보낸 값은 전송 없는 저장이 덮지 않는다`() {
        val id = timeZones.save(GateTimeZone(timezoneName = "야간", timezoneHexData = "이전")).timezoneId!!
        val sync = TransactionTemplate(transactions).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

        TransactionTemplate(transactions).executeWithoutResult {
            timeZones.findById(id).get()
            sync.executeWithoutResult { timeZones.updateSentHex(id, "동기화", "이전") }
            service.update(id, TimeZoneForm(timezoneName = "주간"), "admin", send = false)
        }

        val saved = timeZones.findById(id).get()
        assertEquals("주간" to "동기화", saved.timezoneName to saved.timezoneHexData)
    }

    @Test
    fun `겹친 두 전송 저장 뒤 행은 마지막에 보낸 값과 같다`() {
        fun form(name: String, hour: Int) =
            TimeZoneForm(timezoneName = name, slot1 = TimeZoneSlotForm(fromHour = hour, toHour = 18, monday = true))
        val id = service.create(form("야간", 9), "a", send = true).timezoneId!!
        var later: Thread? = null
        var failure: Throwable? = null

        TransactionTemplate(transactions).executeWithoutResult {
            service.update(id, form("야간", 10), "a", send = true)
            timeZones.flush()
            // 나중 사용자는 09시가 보이는 화면에서 이름만 바꿔 저장한다(장비에는 09시가 나간다).
            later = thread {
                runCatching { service.update(id, form("주간", 9), "b", send = true) }.onFailure { failure = it }
            }
            later!!.join(1_000)
        }
        later!!.join()

        assertEquals(null, failure)
        val saved = timeZones.findById(id).get()
        assertEquals("주간" to "09:00", saved.timezoneName to saved.timezoneFr1)
    }
}
