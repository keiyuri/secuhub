package kr.co.securance.secuhub.web.schedule

import kr.co.securance.secuhub.web.security.AccessScopeProvider
import jakarta.validation.Valid
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.Pattern
import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.domain.entity.DataSend
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateTimeZone
import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.GateTimeZoneRepository
import kr.co.securance.secuhub.protocol.GateLastMode
import kr.co.securance.secuhub.protocol.GateControlCommandBuilder
import kr.co.securance.secuhub.protocol.TimeZoneCommandBuilder
import kr.co.securance.secuhub.server.control.GateLastModeLookup
import kr.co.securance.secuhub.server.control.SND_SERVER_CD
import kr.co.securance.secuhub.web.gate.GateDetailService
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * #6 SR_F_SetupSchedule + #7 SR_F_Schedule 통합 / #15 SR_P_Timezone — 스케줄/타임존 화면
 * (계획서 Phase 5, 2026-08-06 확정: "6번과 7번은 통합 확정").
 *
 * 레거시에는 `SR_F_Schedule.cs`(구버전, 실사용 로직 대부분 주석 처리된 죽은 코드)와
 * `SR_F_SetupSchedule.cs`(현재 라이브 화면 — 3단 콤보 위치/그룹/게이트 필터 + 예약 라디오 +
 * 초기화 체크박스까지 전부 활성)가 중복 존재한다. 이 웹 전환은 **라이브 로직만** 이식한다 —
 * `SR_F_Schedule.cs`의 주석 처리된 `cmbUserSch`/`cmbSecuSch` 관련 코드는 원래도 어떤 이벤트에도
 * 연결돼 있지 않아(빌드는 되지만 죽은 코드) 포팅 대상에서 제외했다.
 */
@Service
class TimeZoneService(
    private val timeZoneRepository: GateTimeZoneRepository,
    private val detailRepository: GateDetailRepository,
    private val dataSendRepository: DataSendRepository,
    private val scopeProvider: AccessScopeProvider,
) {
    private val logger = LoggerFactory.getLogger(TimeZoneService::class.java)

    fun findAllActive(): List<GateTimeZone> = timeZoneRepository.findByUseYnTrueOrderByTimezoneIdDesc()

    /**
     * 신규 타임존을 저장한다. [send]가 false(제어 권한 없음)이면 저장만 하고 [syncAll]로 나중에 보낸다. 레거시 `SaveSchedule`/`SaveScheduleTime`과 동일하게 **저장이 성공하면
     * 자동으로 활성 게이트 전체에 TIME_SYNC(`DATA_TIME`) 명령을 큐에 적재한다** — 별도 "전송" 버튼이
     * 없고 등록 자체가 곧 배포다.
     */
    @Transactional
    fun create(form: TimeZoneForm, requestedBy: String, send: Boolean): GateTimeZone {
        scopeProvider.requireUnrestricted()
        // 레거시는 저장 전에 SelectTimeZoneID(MAX+1)로 ID를 미리 얻어 hex 페이로드에 반영하지만,
        // 여기서는 JPA IDENTITY 채번을 그대로 쓴다 — 우선 빈 hexData로 저장해 PK를 발급받은 뒤
        // 그 PK로 hexData를 계산해 다시 채운다(같은 트랜잭션 내 update, 최종 커밋 결과는 레거시와 동일).
        val entity = timeZoneRepository.saveAndFlush(
            GateTimeZone(
                timezoneName = form.timezoneName,
                timezoneDesc = form.timezoneDesc,
                timezoneHexData = "",
                regUser = requestedBy,
            ),
        )
        // 발급된 ID가 장비 범위를 넘으면 트랜잭션을 되돌려 행을 남기지 않는다.
        check(requireNotNull(entity.timezoneId) <= TimeZoneCommandBuilder.MAX_TIMEZONE_ID) {
            "타임존 ID(1~${TimeZoneCommandBuilder.MAX_TIMEZONE_ID})를 모두 써서 더 등록할 수 없습니다."
        }
        val data = applyForm(entity, form)
        if (send) {
            broadcastToAllGates(data, requestedBy)
        } else {
            // 저장값은 "장비에 마지막으로 보낸 정의"다. 보내지 않았으니 비워 두어야 동기화 전 예약 적용이 막힌다.
            entity.timezoneHexData = ""
        }
        audit("등록", requestedBy, describe(entity, data, send))
        return entity
    }

    /** 수정은 같은 ID의 페이로드를 다시 보내는 것으로 장비에 반영된다. */
    @Transactional
    fun update(timezoneId: Long, form: TimeZoneForm, requestedBy: String, send: Boolean) {
        scopeProvider.requireUnrestricted()
        val entity = requireActive(timezoneId)
        entity.timezoneName = form.timezoneName
        entity.timezoneDesc = form.timezoneDesc
        val lastSent = entity.timezoneHexData
        val data = applyForm(entity, form)
        if (send) broadcastToAllGates(data, requestedBy) else entity.timezoneHexData = lastSent
        audit("수정", requestedBy, describe(entity, data, send))
    }

    /** 장비에서 타임존을 지우는 명령은 프로토콜에 없어, 목록과 동기화 대상에서만 뺀다. */
    @Transactional
    fun delete(timezoneId: Long, requestedBy: String) {
        scopeProvider.requireUnrestricted()
        val entity = requireActive(timezoneId)
        entity.useYn = false
        audit("삭제", requestedBy, "ID=$timezoneId, 이름=${oneLine(entity.timezoneName)}")
    }

    fun formOf(timezoneId: Long): TimeZoneForm? {
        val tz = timeZoneRepository.findById(timezoneId).orElse(null)?.takeIf { it.useYn } ?: return null
        return TimeZoneForm(
            timezoneName = tz.timezoneName,
            timezoneDesc = tz.timezoneDesc.orEmpty(),
            slot1 = TimeZoneSlotForm.of(tz.timezoneFr1, tz.timezoneTo1, tz.timezoneDay1),
            slot2 = TimeZoneSlotForm.of(tz.timezoneFr2, tz.timezoneTo2, tz.timezoneDay2),
            slot3 = TimeZoneSlotForm.of(tz.timezoneFr3, tz.timezoneTo3, tz.timezoneDay3),
            slot4 = TimeZoneSlotForm.of(tz.timezoneFr4, tz.timezoneTo4, tz.timezoneDay4),
        )
    }

    private fun requireActive(timezoneId: Long): GateTimeZone =
        timeZoneRepository.findForUpdate(timezoneId)?.takeIf { it.useYn }
            ?: throw NoSuchElementException("타임존을 찾을 수 없습니다: $timezoneId")

    /** 화면 값을 컬럼에 옮기고 장비 전송용 26바이트를 만든다. */
    private fun applyForm(entity: GateTimeZone, form: TimeZoneForm): ByteArray {
        val slotForms = listOf(form.slot1, form.slot2, form.slot3, form.slot4)
        val hexBytes = TimeZoneCommandBuilder.buildTimezoneHexData(
            requireNotNull(entity.timezoneId).toInt(),
            slotForms.map { it.toBuilderSlot() },
        )
        entity.timezoneHexData = HexCodec.toHex(hexBytes)
        slotForms.forEachIndexed { index, slot ->
            // fr/to는 컬럼이 따로라 "HH:mm"씩 나눠 저장한다.
            val from = if (slot.isBlank()) "" else "%02d:%02d".format(slot.fromHour, slot.fromMinute)
            val to = if (slot.isBlank()) "" else "%02d:%02d".format(slot.toHour, slot.toMinute)
            val days = slot.dayKeys().joinToString(",")
            when (index) {
                0 -> { entity.timezoneFr1 = from; entity.timezoneTo1 = to; entity.timezoneDay1 = days }
                1 -> { entity.timezoneFr2 = from; entity.timezoneTo2 = to; entity.timezoneDay2 = days }
                2 -> { entity.timezoneFr3 = from; entity.timezoneTo3 = to; entity.timezoneDay3 = days }
                3 -> { entity.timezoneFr4 = from; entity.timezoneTo4 = to; entity.timezoneDay4 = days }
            }
        }
        return hexBytes
    }

    /** #7 "동기화" 버튼 — 등록된 모든 활성 타임존을 다시 전체 게이트에 전송한다(레거시 `pbSync`). */
    @Transactional
    fun syncAll(requestedBy: String, confirmed: String): Int {
        scopeProvider.requireUnrestricted()
        // 먼저 전부 만들어, 잘못된 행이 하나라도 있으면 아무것도 보내지 않는다.
        val rows = findAllActive()
        val definitions = rows.map { it to TimeZoneDefinition.dataOf(it) }
        // 다른 사용자가 저장만 한 값이 제어 권한자가 보지 못한 채 장비에 나가지 않게 한다.
        val unsent = staleToken(rows)
        check(unsent.isEmpty() || unsent == confirmed) {
            "아직 보내지 않은 타임존이 화면을 연 뒤에 바뀌었습니다. 값을 확인하고 동기화를 다시 실행하세요."
        }
        val unsentIds = staleIds(rows)
        for ((tz, data) in definitions) {
            val stale = !TimeZoneDefinition.matchesSent(tz)
            // 보낸 곳이 없는데 저장값을 맞추면, 장비에 없는 정의로 예약을 적용하게 된다.
            check(broadcastToAllGates(data, requestedBy) > 0) { "전송할 게이트가 없습니다." }
            if (stale) {
                val id = requireNotNull(tz.timezoneId)
                // 원본 클라이언트도 같은 행을 고치므로, 읽은 뒤 바뀐 행은 덮어쓰지 않고 전체를 되돌린다.
                check(timeZoneRepository.updateSentHex(id, HexCodec.toHex(data), tz.timezoneHexData) == 1) {
                    "타임존 ${id}이(가) 동기화하는 동안 수정되었습니다. 다시 시도하세요."
                }
            }
        }
        audit("동기화", requestedBy, "타임존 ${definitions.size}건, 보낸 값이 달랐던 ID=${unsentIds.joinToString(",").ifEmpty { "없음" }}")
        return definitions.size
    }

    /** 장비에 보낸 정의가 화면에 보이는 값과 달라, 동기화 전에는 적용할 수 없는 타임존 ID. */
    fun staleIds(timezones: List<GateTimeZone>): List<Long> =
        timezones.filterNot(TimeZoneDefinition::matchesSent).mapNotNull { it.timezoneId }.sorted()

    /** 화면에서 확인한 미전송 타임존의 ID와 정의. 동기화할 때 그사이 바뀌었는지 비교한다. */
    fun staleToken(timezones: List<GateTimeZone>): String =
        timezones.filterNot(TimeZoneDefinition::matchesSent)
            .sortedBy { it.timezoneId }
            .joinToString(",") { tz ->
                val data = runCatching { HexCodec.toHex(TimeZoneDefinition.dataOf(tz)) }.getOrDefault("?")
                "${tz.timezoneId}:$data"
            }

    private fun describe(tz: GateTimeZone, data: ByteArray, sent: Boolean): String =
        "ID=${tz.timezoneId}, 이름=${oneLine(tz.timezoneName)}, 전송=${if (sent) "Y" else "N"}, 정의=${HexCodec.toHex(data)}"

    /** 저장한 사람과 보낸 사람이 다를 수 있어 둘 다 남긴다. 롤백된 변경이 기록되지 않도록 커밋된 뒤에 쓴다. */
    private fun audit(action: String, actor: String, detail: String) {
        val write = { logger.info("[타임존변경] {} 작업자={}, {}", action, oneLine(actor), detail) }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            write()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = write()
        })
    }

    // 이름에 줄바꿈을 넣어 가짜 기록을 끼워 넣는 것을 막는다.
    private fun oneLine(value: String): String = value.replace(Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]"), "_")

    /** @return 전송 등록한 레인 수. */
    private fun broadcastToAllGates(timezoneData: ByteArray, requestedBy: String): Int {
        val packet = GateControlCommandBuilder.buildTimeSyncCommand(timezoneData)
        val hex = HexCodec.toHex(packet)
        val targets = detailRepository.findByUseYnTrueOrderByDtlIp()
        if (targets.isEmpty()) return 0
        val now = LocalDateTime.now().format(SND_DATE_FORMAT)
        dataSendRepository.saveAll(
            targets.map { detail ->
                DataSend(
                    sndDate = now,
                    dtlIp = detail.dtlIp,
                    dtlLaneNo = detail.dtlLaneNo,
                    dtlType = detail.dtlType,
                    dtlId = detail.dtlId ?: 0,
                    locId = detail.location.locId ?: 0,
                    grpId = detail.group.grpId ?: 0,
                    sndUser = requestedBy,
                    // 컬럼 누락 수정(2026-09-08, 운영 DB 실측) — reg_user/snd_server_cd 참고는 DataSend.kt 필드 KDoc.
                    regUser = requestedBy,
                    sndServerCd = SND_SERVER_CD,
                    sndTypeCd = "DATA_TIME",
                    sndRaw = hex,
                )
            },
        )
        return targets.size
    }

    private companion object {
        val SND_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    }
}

data class TimeZoneForm(
    @field:NotBlank(message = "명칭을 입력하세요")
    @field:Size(max = 100, message = "명칭은 100자 이하여야 합니다")
    var timezoneName: String = "",
    @field:Size(max = 200, message = "설명은 200자 이하여야 합니다")
    var timezoneDesc: String = "",
    // @field:Valid — 중첩 폼(슬롯)의 제약을 실제로 검증하려면 캐스케이드 애너테이션이 필요하다.
    // 이게 없으면 TimeZoneSlotForm의 @Min/@Max는 바인딩 단계에서 전혀 평가되지 않고, 범위를
    // 벗어난 값이 그대로 TimeZoneCommandBuilder.Slot의 require()까지 흘러가 컨트롤러
    // BindingResult가 아닌 IllegalArgumentException(→ 500 에러 페이지)으로 터진다
    // (2026-08-20 Opus 전체 리뷰 지적).
    @field:Valid
    var slot1: TimeZoneSlotForm = TimeZoneSlotForm(),
    @field:Valid
    var slot2: TimeZoneSlotForm = TimeZoneSlotForm(),
    @field:Valid
    var slot3: TimeZoneSlotForm = TimeZoneSlotForm(),
    @field:Valid
    var slot4: TimeZoneSlotForm = TimeZoneSlotForm(),
) {
    @get:AssertTrue(message = "사용하는 구간은 요일을 고르고 시작 시각이 종료 시각보다 빨라야 하며, 1개 이상 필요합니다")
    val validSlots: Boolean
        get() {
            val slots = listOf(slot1, slot2, slot3, slot4)
            return slots.any { !it.isBlank() } && slots.all { it.isUnusedOrComplete() }
        }
}

/**
 * 타임존 슬롯 1개 입력 — 값을 전혀 입력하지 않으면(모두 0/미체크) "미사용 슬롯"으로 취급한다.
 *
 * `@Min/@Max`는 [TimeZoneCommandBuilder.Slot]의 `require(fromHour in 0..23)` 등과 동일한 범위를
 * 폼 바인딩 단계에서 미리 강제한다(2026-08-20 Opus 전체 리뷰 지적 — 이전에는 이 폼에 아무 제약이
 * 없어 `fromHour=99` 같은 값이 `binding.hasErrors()`를 통과한 뒤 서비스 계층의 `require()`에서
 * `IllegalArgumentException`으로 터져 필드 오류 대신 500 에러 페이지가 떴다).
 */
data class TimeZoneSlotForm(
    @field:Min(0) @field:Max(23)
    var fromHour: Int = 0,
    @field:Min(0) @field:Max(59)
    var fromMinute: Int = 0,
    @field:Min(0) @field:Max(23)
    var toHour: Int = 0,
    @field:Min(0) @field:Max(59)
    var toMinute: Int = 0,
    var sunday: Boolean = false,
    var monday: Boolean = false,
    var tuesday: Boolean = false,
    var wednesday: Boolean = false,
    var thursday: Boolean = false,
    var friday: Boolean = false,
    var saturday: Boolean = false,
    var holiday1: Boolean = false,
    var holiday2: Boolean = false,
) {
    fun isBlank(): Boolean = dayKeys().isEmpty()

    fun isUnusedOrComplete(): Boolean =
        if (isBlank()) {
            fromHour == 0 && fromMinute == 0 && toHour == 0 && toMinute == 0
        } else {
            fromHour * 60 + fromMinute < toHour * 60 + toMinute
        }

    /** `timezone_day*`에 저장하는 키. 원본 클라이언트가 같은 DB를 읽으므로 그 표기를 따른다. */
    fun dayKeys(): List<String> = buildList {
        if (sunday) add("sunday")
        if (monday) add("monday")
        if (tuesday) add("tuesday")
        if (wednesday) add("wednesday")
        if (thursday) add("thursday")
        if (friday) add("friday")
        if (saturday) add("saturday")
        if (holiday1) add("user1")
        if (holiday2) add("user2")
    }

    fun toBuilderSlot(): TimeZoneCommandBuilder.Slot = TimeZoneCommandBuilder.Slot(
        fromHour = fromHour,
        fromMinute = fromMinute,
        toHour = toHour,
        toMinute = toMinute,
        days = TimeZoneCommandBuilder.DaySelection(
            sunday = sunday, monday = monday, tuesday = tuesday, wednesday = wednesday,
            thursday = thursday, friday = friday, saturday = saturday,
            user1 = holiday1, user2 = holiday2,
        ),
    )

    companion object {
        /** 저장된 컬럼에서 화면 값을 되살린다. 이전에 한글 요일로 저장된 행도 읽는다. */
        fun of(from: String?, to: String?, days: String?): TimeZoneSlotForm {
            val keys = days.orEmpty().split(',').map { it.trim().lowercase() }.toSet()
            fun has(english: String, korean: String) = english in keys || korean in keys
            fun part(time: String?, index: Int) = time?.split(':')?.getOrNull(index)?.toIntOrNull() ?: 0
            return TimeZoneSlotForm(
                fromHour = part(from, 0),
                fromMinute = part(from, 1),
                toHour = part(to, 0),
                toMinute = part(to, 1),
                sunday = has("sunday", "일"),
                monday = has("monday", "월"),
                tuesday = has("tuesday", "화"),
                wednesday = has("wednesday", "수"),
                thursday = has("thursday", "목"),
                friday = has("friday", "금"),
                saturday = has("saturday", "토"),
                holiday1 = "user1" in keys,
                holiday2 = "user2" in keys,
            )
        }
    }
}

/**
 * #6 SetupSchedule — 위치/그룹/게이트(선택) 단위로 예약 모드를 일괄 적용한다.
 *
 * 운영모드·보안모드 라디오는 레거시 `rbUserSch01~10`/`rbSecuSch01~04`의 "예약 슬롯 번호"와
 * 1:1 대응이라(선택한 라디오 = 곧 슬롯 번호) 화면에서 별도로 슬롯 번호를 입력받지 않고
 * [USER_MODE_SLOTS]/[SECU_MODE_SLOTS] 매핑으로 계산한다.
 *
 * 폐쇄 조합 "CD"/"DC"/"FD"/"DF"는 [GateControlCommandBuilder.buildModeChangeCommand]가 문서의 운영 모드
 * 0x07~0x0A로 바꾼다(레거시는 Normal로 보냈다).
 */
@Service
class ScheduleApplyService(
    private val detailRepository: GateDetailRepository,
    private val dataSendRepository: DataSendRepository,
    private val scopeProvider: AccessScopeProvider,
    private val lastModeLookup: GateLastModeLookup,
    private val timeZoneRepository: GateTimeZoneRepository,
) {
    /**
     * 예약 모드 명령은 `analysisYn`(분석/제어 대상) 여부와 무관하게 적용 대상이다 — 레거시
     * `SelectGateDtlIPList`/`InsertSendDataAll`(타임존 동기화, [TimeZoneService.broadcastToAllGates]
     * 참고)과 동일하게 레인 자신의 `useYn`만 확인하고 `analysisYn`은 확인하지 않는다(2026-08-20
     * 사용자 확인: "분석=N도 포함, 사용=Y만 필터"). 화면(ScheduleController.index)의 레인 콤보도
     * 동일 조건([GateDetailService.findByGroupForSchedule])을 쓴다.
     *
     * 다만 소속 그룹·위치의 `useYn`은 레인 자신의 useYn과 별개로 항상 강제한다 — 위치/그룹 콤보는
     * 활성 항목만 보여주므로 정상 경로에서는 비활성 위치/그룹이 선택되지 않지만, 조작된 POST로
     * 비활성 위치·그룹의 locId/grpId/dtlId를 직접 보내면 그 아래 useYn=true인 레인에까지 예약
     * 명령이 나갈 수 있었다(2026-08-20 Codex 적대적 리뷰 지적 — 상위 계층 비활성화 우회 경로,
     * GateResetController.filterByGroupMembership과 동일한 문제).
     */
    @Transactional(readOnly = true)
    fun targets(locId: Long?, grpId: Long?, dtlId: Long?): List<GateDetail> {
        val scope = scopeProvider.current()
        val found = findTargets(locId, grpId, dtlId)
        if (!scope.restricted) return found
        return found.filter { scope.allows(it.location.locId, it.group.grpId) }
    }

    private fun findTargets(locId: Long?, grpId: Long?, dtlId: Long?): List<GateDetail> {
        if (dtlId != null) {
            val detail = detailRepository.findByIdAndUseYnTrueWithActiveParents(dtlId) ?: return emptyList()
            return listOf(detail)
        }
        if (grpId != null) return detailRepository.findByGroup_GrpIdAndUseYnTrue(grpId)
        if (locId != null) return detailRepository.findByLocation_LocIdAndUseYnTrue(locId)
        return emptyList()
    }

    @Transactional
    fun applyMode(form: ScheduleApplyForm, requestedBy: String): Int {
        val gates = targets(form.locId, form.grpId, form.dtlId)
        if (gates.isEmpty()) return 0

        val userMode = form.userMode.ifBlank { GateLastMode.KEEP }.uppercase()
        val secuMode = form.secuMode.ifBlank { GateLastMode.KEEP }.uppercase()

        val timeDataUser = form.userTimezoneId?.let {
            val slot = checkNotNull(USER_MODE_SLOTS[userMode]) { USER_MODE_REQUIRED }
            TimeZoneCommandBuilder.buildScheduleReference(slot, requireSent(it))
        }
        val timeDataSecu = form.secuTimezoneId?.let {
            TimeZoneCommandBuilder.buildScheduleReference(SECU_MODE_SLOTS[secuMode] ?: 0x00, requireSent(it))
        }

        val keeps = userMode == GateLastMode.KEEP || secuMode == GateLastMode.KEEP
        insertBulk(gates, timeDataUser, timeDataSecu, requestedBy) { detail ->
            // 고르지 않은 모드도 본문에 실리므로 레인마다 마지막 모드로 채운다.
            val last = if (keeps) lastModeLookup.find(detail.dtlIp, detail.dtlLaneNo) else null
            ModeCommand(GateLastMode.fill(userMode + secuMode, last))
        }
        return gates.size
    }

    /** 장비는 타임존을 번호로만 참조하므로, 그 번호에 다른 정의가 있을 수 있으면 적용하지 않는다. */
    private fun requireSent(timezoneId: Long): Int {
        val tz = timeZoneRepository.findById(timezoneId).orElse(null)?.takeIf { it.useYn }
        check(tz != null) { "선택한 타임존을 찾을 수 없습니다." }
        check(!TimeZoneDefinition.isEmpty(tz)) { "'${tz.timezoneName}' 타임존에는 요일을 고른 구간이 없습니다." }
        check(TimeZoneDefinition.matchesSent(tz)) {
            "'${tz.timezoneName}' 타임존은 아직 장비에 보내지 않았거나, 보낸 값이 화면에 보이는 값과 다릅니다. [전체 게이트 동기화]를 먼저 실행하세요."
        }
        return timezoneId.toInt()
    }

    /**
     * 레거시 `cbSchdRst` 체크박스 — 대상 게이트에 "NA+NA" 명령을 다시 보내 예약을 해제한다.
     * 본문에 "변경 없음" 값이 없어 그대로 보내면 닫아 둔 게이트가 카드 통행으로 바뀌므로 마지막 모드를 함께 싣는다.
     */
    @Transactional
    fun resetMode(locId: Long?, grpId: Long?, dtlId: Long?, requestedBy: String): Int {
        val gates = targets(locId, grpId, dtlId)
        if (gates.isEmpty()) return 0
        insertBulk(gates, null, null, requestedBy) { detail ->
            ModeCommand(GateControlCommandBuilder.SCHEDULE_RELEASE_TYPE, lastModeLookup.find(detail.dtlIp, detail.dtlLaneNo))
        }
        return gates.size
    }

    /** @property releaseMode 예약 해제에만 싣는 마지막 모드. */
    private data class ModeCommand(val code: String, val releaseMode: GateLastMode? = null)

    private fun insertBulk(
        gates: List<GateDetail>,
        timeDataUser: ByteArray?,
        timeDataSecu: ByteArray?,
        requestedBy: String,
        commandOf: (GateDetail) -> ModeCommand,
    ) {
        val now = LocalDateTime.now().format(SND_DATE_FORMAT)
        val rows = gates.map { detail ->
            val command = commandOf(detail)
            val packet = GateControlCommandBuilder.buildModeChangeCommand(
                detail.dtlLaneNo, command.code, timeDataUser, timeDataSecu, lastMode = command.releaseMode,
            )
            DataSend(
                sndDate = now,
                dtlIp = detail.dtlIp,
                dtlLaneNo = detail.dtlLaneNo,
                dtlType = detail.dtlType,
                dtlId = detail.dtlId ?: 0,
                locId = detail.location.locId ?: 0,
                grpId = detail.group.grpId ?: 0,
                sndUser = requestedBy,
                // 컬럼 누락 수정(2026-09-08, 운영 DB 실측) — reg_user/snd_server_cd 참고는 DataSend.kt 필드 KDoc.
                regUser = requestedBy,
                sndServerCd = SND_SERVER_CD,
                sndTypeCd = "MODE_${command.code}",
                sndRaw = HexCodec.toHex(packet),
            )
        }
        dataSendRepository.saveAll(rows)
    }

    companion object {
        /** 레거시 `rbUserSch01~10`의 순서 = 예약 슬롯 번호(0x01~0x0A). */
        val USER_MODE_SLOTS: Map<String, Int> = linkedMapOf(
            "CC" to 0x01, "CF" to 0x02, "FC" to 0x03, "FF" to 0x04, "OP" to 0x05,
            "CL" to 0x06, "CD" to 0x07, "DC" to 0x08, "FD" to 0x09, "DF" to 0x0A,
        )

        /** 레거시 `rbSecuSch01~05`의 순서 = 예약 슬롯 번호(0x00~0x04). "NA"=변경 없음(기본), "HH"=HighHigh. */
        val SECU_MODE_SLOTS: Map<String, Int> = linkedMapOf(
            "NA" to 0x00, "LM" to 0x01, "MM" to 0x02, "HM" to 0x03, "HH" to 0x04,
        )

        private val SND_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    }
}

// Codex 리뷰 지적: GateControlController.ModeChangeForm과 동일하게, 화면(schedule/index.html)이
// 제공하는 선택지(USER_MODE_SLOTS/SECU_MODE_SLOTS의 키)와 정확히 일치하는 화이트리스트를 걸어
// tb_data_snd.snd_type_cd(="MODE_$combined")에 임의 문자열이 저장되는 것을 막는다.
data class ScheduleApplyForm(
    var locId: Long? = null,
    var grpId: Long? = null,
    var dtlId: Long? = null,
    @field:Pattern(regexp = "NA|CC|CF|FC|FF|OP|CL|CD|DC|FD|DF", message = "허용되지 않은 운영 모드입니다")
    var userMode: String = GateLastMode.KEEP,
    @field:Pattern(regexp = "NA|LM|MM|HM|HH", message = "허용되지 않은 보안 모드입니다")
    var secuMode: String = GateLastMode.KEEP,
    var userTimezoneId: Long? = null,
    var secuTimezoneId: Long? = null,
) {
    @get:AssertTrue(message = "적용할 모드나 타임존을 선택하세요. 예약을 지우려면 [예약 초기화(해제)]를 누르세요")
    val anySelected: Boolean
        get() = userMode != GateLastMode.KEEP || secuMode != GateLastMode.KEEP ||
            userTimezoneId != null || secuTimezoneId != null

    // 장비는 타임존 시간에 바꿀 모드를 함께 받는다. 비워 두면 어떤 모드로 바꿀지 정할 수 없다.
    @get:AssertTrue(message = USER_MODE_REQUIRED)
    val userTimezoneHasMode: Boolean
        get() = userTimezoneId == null || userMode != GateLastMode.KEEP

    /** @property key 확인값. 확인한 뒤 다른 타임존을 비우면 값이 달라져 다시 묻는다. */
    data class BlankTimezone(val key: String, val names: String)

    /**
     * 고르지 않은 타임존, 둘 다 골랐으면 null. 본문에는 두 칸이 항상 있어 빈 쪽은 해제와 같은 0으로 나가는데,
     * 상태 보고에 현재 예약이 없어 기존 값으로 채울 수 없다.
     */
    val blankTimezone: BlankTimezone?
        get() {
            val blank = buildList {
                if (userTimezoneId == null) add("USER" to "운영모드 타임존")
                if (secuTimezoneId == null) add("SECU" to "보안모드 타임존")
            }
            if (blank.isEmpty()) return null
            return BlankTimezone(blank.joinToString(",") { it.first }, blank.joinToString("과 ") { it.second })
        }
}

private const val USER_MODE_REQUIRED = "운영모드 타임존에 적용할 운영 모드를 선택하세요"

private const val SAVED_ONLY_MESSAGE =
    "타임존을 저장했습니다. 게이트에는 보내지 않았습니다. 제어 권한 사용자가 [전체 게이트 동기화]를 눌러야 적용됩니다."

@Controller
@RequestMapping("/schedule")
class ScheduleController(
    private val timeZoneService: TimeZoneService,
    private val scheduleApplyService: ScheduleApplyService,
    private val locationService: GateLocationService,
    private val groupService: GateGroupService,
    private val detailService: GateDetailService,
    private val menuProvider: MenuProvider,
    private val fireGuard: kr.co.securance.secuhub.web.gate.FireCommandGuard,
    private val lastModeGuard: kr.co.securance.secuhub.web.gate.LastModeGuard,
) {
    @GetMapping
    fun index(
        @RequestParam(required = false) locId: Long?,
        @RequestParam(required = false) grpId: Long?,
        @RequestParam(required = false) dtlId: Long?,
        model: Model,
        @RequestParam(required = false) editId: Long? = null,
    ): String {
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "스케줄/타임존 관리")
        model.addAttribute("canControl", canControl())
        val timezones = timeZoneService.findAllActive()
        model.addAttribute("timezones", timezones)
        model.addAttribute("staleTimezoneIds", timeZoneService.staleIds(timezones).joinToString(", "))
        model.addAttribute("staleToken", timeZoneService.staleToken(timezones))
        val editing = editId?.let { timeZoneService.formOf(it) }
        model.addAttribute("editingId", editId.takeIf { editing != null })
        model.addAttribute("timezoneForm", editing ?: TimeZoneForm())

        // 관리(CRUD) 목록 화면이 아니므로 '사용=Y' 대상만 노출한다(2026-08-20 "예외 없이 전체 목록
        // 조회에 적용" 지시). 단, 레인 콤보(detailsForGrp)는 예약 명령이 analysisYn과 무관하게
        // 적용되므로 '분석' 컬럼은 확인하지 않는다(2026-08-20 사용자 확인: "분석=N도 포함, 사용=Y만
        // 필터" — GateDetailService.findByGroupForSchedule 참고).
        model.addAttribute("allLocations", locationService.findAllActive())
        // 위치를 바꿔도 GET에는 이전 그룹/게이트 값이 남는다 — 화면은 "전체"인데 옛 대상으로 전송되지 않도록 버린다.
        val groups = locId?.let { groupService.findAllActiveByLocation(it) } ?: emptyList()
        val selectedGrpId = grpId?.takeIf { id -> groups.any { it.grpId == id } }
        val details = selectedGrpId?.let { detailService.findByGroupForSchedule(it) } ?: emptyList()
        val selectedDtlId = dtlId?.takeIf { id -> details.any { it.dtlId == id } }

        model.addAttribute("groupsForLoc", groups)
        model.addAttribute("detailsForGrp", details)
        model.addAttribute("selectedLocId", locId)
        model.addAttribute("selectedGrpId", selectedGrpId)
        model.addAttribute("selectedDtlId", selectedDtlId)
        // 화재 확인으로 되돌아온 경우에는 선택했던 모드가 flash로 넘어온다 — 덮어쓰면 확인 후
        // 재전송 때 기본 모드가 전송된다.
        if (!model.containsAttribute("applyForm")) {
            model.addAttribute("applyForm", ScheduleApplyForm(locId = locId, grpId = selectedGrpId, dtlId = selectedDtlId))
        }
        return "schedule/index"
    }

    @PostMapping("/timezones")
    fun createTimezone(
        @Validated @ModelAttribute("timezoneForm") form: TimeZoneForm,
        binding: BindingResult,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (binding.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", firstError(binding))
            return "redirect:/schedule"
        }
        try {
            timeZoneService.create(form, currentUsername(), send = canControl())
        } catch (ex: IllegalStateException) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.message)
            return "redirect:/schedule"
        }
        redirectAttributes.addFlashAttribute(
            "message",
            if (canControl()) "타임존이 등록되었고, 전체 게이트에 시간 동기화 명령을 전송했습니다." else SAVED_ONLY_MESSAGE,
        )
        return "redirect:/schedule"
    }

    @PostMapping("/timezones/{timezoneId}")
    fun updateTimezone(
        @PathVariable timezoneId: Long,
        @Validated @ModelAttribute("timezoneForm") form: TimeZoneForm,
        binding: BindingResult,
        redirectAttributes: RedirectAttributes,
    ): String {
        if (binding.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", firstError(binding))
            return "redirect:/schedule?editId=$timezoneId"
        }
        timeZoneService.update(timezoneId, form, currentUsername(), send = canControl())
        redirectAttributes.addFlashAttribute(
            "message",
            if (canControl()) "타임존을 수정하고 전체 게이트에 다시 전송했습니다." else SAVED_ONLY_MESSAGE,
        )
        return "redirect:/schedule"
    }

    @PostMapping("/timezones/{timezoneId}/delete")
    fun deleteTimezone(@PathVariable timezoneId: Long, redirectAttributes: RedirectAttributes): String {
        timeZoneService.delete(timezoneId, currentUsername())
        redirectAttributes.addFlashAttribute("message", "타임존을 삭제했습니다. 장비에 이미 저장된 값은 바뀌지 않습니다.")
        return "redirect:/schedule"
    }

    private fun firstError(binding: BindingResult): String =
        binding.allErrors.firstOrNull()?.defaultMessage ?: "입력값을 확인하세요."

    @PostMapping("/timezones/sync")
    fun syncTimezones(
        redirectAttributes: RedirectAttributes,
        @RequestParam(defaultValue = "") confirmStale: String = "",
    ): String {
        val count = try {
            timeZoneService.syncAll(currentUsername(), confirmStale)
        } catch (ex: IllegalStateException) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.message)
            return "redirect:/schedule"
        }
        redirectAttributes.addFlashAttribute("message", "등록된 타임존 ${count}건을 전체 게이트에 재전송했습니다.")
        return "redirect:/schedule"
    }

    @PostMapping("/apply")
    fun apply(
        @Validated @ModelAttribute("applyForm") form: ScheduleApplyForm,
        binding: BindingResult,
        redirectAttributes: RedirectAttributes,
        @RequestParam(defaultValue = "false") confirmFire: Boolean = false,
        @RequestParam(required = false) confirmMode: List<String>? = null,
        @RequestParam(defaultValue = "") confirmBlank: String = "",
    ): String {
        if (binding.hasErrors()) {
            redirectAttributes.addFlashAttribute("errorMessage", firstError(binding))
            redirectAttributes.addFlashAttribute("applyForm", form)
            return redirectTo(form.locId, form.grpId, form.dtlId)
        }
        val modeCode = form.userMode + form.secuMode
        val lanes = lanesOf(form)
        val fireWarning = fireGuard.warning(modeCode, lanes)
        val modeWarning = lastModeGuard.keepWarning(modeCode, lanes, confirmMode.orEmpty())
        val blank = form.blankTimezone
        if ((fireWarning != null && !confirmFire) || modeWarning != null || (blank != null && confirmBlank != blank.key)) {
            redirectAttributes.addFlashAttribute("fireWarning", fireWarning)
            redirectAttributes.addFlashAttribute("blankTimezone", blank)
            // 해제 폼과 이름을 나눠, 적용의 경고가 해제 폼에도 나타나지 않게 한다.
            redirectAttributes.addFlashAttribute("applyModeWarning", lastModeGuard.keepWarning(modeCode, lanes))
            redirectAttributes.addFlashAttribute("applyForm", form)
            return redirectTo(form.locId, form.grpId, form.dtlId)
        }
        val count = try {
            scheduleApplyService.applyMode(form, currentUsername())
        } catch (ex: IllegalStateException) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.message)
            redirectAttributes.addFlashAttribute("applyForm", form)
            return redirectTo(form.locId, form.grpId, form.dtlId)
        }
        redirectAttributes.addFlashAttribute(
            "message",
            if (count > 0) "예약 모드 명령을 게이트 ${count}대에 전송 대기열로 등록했습니다." else "대상 게이트가 없습니다(위치를 선택하세요).",
        )
        return redirectTo(form.locId, form.grpId, form.dtlId)
    }

    @PostMapping("/reset")
    fun reset(
        @ModelAttribute("applyForm") form: ScheduleApplyForm,
        redirectAttributes: RedirectAttributes,
        @RequestParam(defaultValue = "false") confirmFire: Boolean = false,
        @RequestParam(required = false) confirmMode: List<String>? = null,
    ): String {
        val lanes = lanesOf(form)
        val fireWarning = fireGuard.warning(GateControlCommandBuilder.SCHEDULE_RELEASE_TYPE, lanes)
        val modeWarning = lastModeGuard.warning(lanes, confirmMode.orEmpty())
        if ((fireWarning != null && !confirmFire) || modeWarning != null) {
            // 이미 확인한 경고도 함께 다시 보여 준다. 하나만 보이면 다음 전송에서 다른 확인이 빠져 끝없이 되돌아온다.
            redirectAttributes.addFlashAttribute("fireWarning", fireWarning)
            redirectAttributes.addFlashAttribute("modeWarning", lastModeGuard.warning(lanes))
            return redirectTo(form.locId, form.grpId, form.dtlId)
        }
        val count = scheduleApplyService.resetMode(form.locId, form.grpId, form.dtlId, currentUsername())
        redirectAttributes.addFlashAttribute(
            "message",
            if (count > 0) "게이트 ${count}대의 예약 모드를 해제했습니다." else "대상 게이트가 없습니다(위치를 선택하세요).",
        )
        return redirectTo(form.locId, form.grpId, form.dtlId)
    }

    private fun lanesOf(form: ScheduleApplyForm): List<Pair<String, Int>> =
        scheduleApplyService.targets(form.locId, form.grpId, form.dtlId).map { it.dtlIp to it.dtlLaneNo }

    private fun redirectTo(locId: Long?, grpId: Long?, dtlId: Long?): String {
        val params = buildList {
            locId?.let { add("locId=$it") }
            grpId?.let { add("grpId=$it") }
            dtlId?.let { add("dtlId=$it") }
        }
        return "redirect:/schedule" + if (params.isEmpty()) "" else "?" + params.joinToString("&")
    }

    /** 장치에 명령을 보낼 수 있는지. 관리자 권한만으로는 보낼 수 없다([SecurityConfig]와 같은 기준). */
    private fun canControl(): Boolean =
        SecurityContextHolder.getContext().authentication?.authorities.orEmpty().any { it.authority == "ROLE_CONTROL" }

    private fun currentUsername(): String = SecurityContextHolder.getContext().authentication?.name ?: "system"
}
