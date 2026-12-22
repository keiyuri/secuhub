package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.domain.repository.DataReceiveAckRepository
import kr.co.securance.secuhub.protocol.DeviceConfigCodec
import kr.co.securance.secuhub.protocol.DeviceConfigCodec.Block
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

/** 화면 한 줄 — 항목 이름과 장비가 돌려준 값. */
data class DeviceValue(val name: String, val value: String)

@Service
class DeviceReplyService(private val ackRepository: DataReceiveAckRepository) {

    fun latestAckId(): Long = ackRepository.findTopByOrderByAckIdDesc()?.ackId ?: 0L

    /** [sinceAckId] 뒤에 도착한 [block] 응답 중 이 레인의 최신 값. 아직 없으면 null. */
    fun read(dtlIp: String, laneNo: Int, block: Block, sinceAckId: Long): List<DeviceValue>? =
        ackRepository.findTop100ByDtlIpAndAckIdGreaterThanOrderByAckIdDesc(dtlIp, sinceAckId)
            .asSequence()
            .mapNotNull { ack -> runCatching { HexCodec.fromHex(ack.ackRaw.orEmpty()) }.getOrNull() }
            .mapNotNull { DeviceConfigCodec.parseReply(it) }
            .filter { it.first == block }
            .flatMap { it.second }
            .firstOrNull { it[0].toInt() and 0xFF == laneNo }
            ?.let { describe(block, it) }

    fun describe(block: Block, record: ByteArray): List<DeviceValue> {
        fun at(offset: Int) = (record[offset].toInt() and 0xFF).toString()
        return when (block) {
            Block.SETTING -> listOf(
                DeviceValue("운영 모드 코드", at(1)),
                DeviceValue("보안 모드 코드", at(2)),
                DeviceValue("IN 시간", at(11)),
                DeviceValue("OUT 시간", at(12)),
                DeviceValue("NoAccess 시간", at(13)),
            )
            Block.MOTOR -> MOTOR_FIELDS.flatMapIndexed { index, name ->
                listOf(DeviceValue("MAIN $name", at(1 + index)), DeviceValue("SUB $name", at(9 + index)))
            }
            Block.SERVO -> SERVO_ITEMS.flatMap { (type, name) ->
                listOf(DeviceValue("MAIN $name", at(type)), DeviceValue("SUB $name", at(28 + type)))
            }
            Block.NCNO -> listOf(DeviceValue("접점", if (record[1].toInt() == 1) "NO" else "NC"))
            Block.FUNCTION -> {
                // 실장비는 지정하지 않은 이름을 FF로 채워 보내므로 출력 가능한 문자만 남긴다.
                val name = String(record, 1, DeviceConfigCodec.FUNCTION_NAME_LENGTH, Charsets.ISO_8859_1)
                    .filter { it in ' '..'~' }
                    .trim()
                listOf(DeviceValue("이름", name)) +
                    FUNCTION_ITEMS.map { (type, label) -> DeviceValue(label, at(32 + type)) }
            }
        }
    }

    companion object {
        private val MOTOR_FIELDS = listOf("초기 속도", "초기 카운트", "열림 속도", "열림 카운트", "닫힘 속도", "닫힘 카운트", "버전", "오류 횟수")

        private val DIRECTION_ITEMS = listOf("AccelerationTime", "MaxSpeed", "StopCount", "MaxCurrent", "StopCurrent", "ReMoveSet", "ReMoveCurrent")

        /** 서보 항목 번호 → 이름. 20~22, 25~28은 예약 영역이라 뺀다. */
        val SERVO_ITEMS: Map<Int, String> = buildMap {
            DIRECTION_ITEMS.forEachIndexed { index, name -> put(1 + index, "CCW_$name") }
            DIRECTION_ITEMS.forEachIndexed { index, name -> put(8 + index, "CW_$name") }
            put(15, "CCW_Position")
            put(16, "Center_Position")
            put(17, "CW_Position")
            put(18, "Init_Speed")
            put(19, "Init_MaxCurrent")
            put(23, "Center_MaxSpeed")
            put(24, "Center_StopCount")
        }

        /** 기능 항목 번호 → 이름과 허용 상한. */
        val FUNCTION_ITEMS: Map<Int, String> = linkedMapOf(
            1 to "VOICE TYPE", 2 to "CLOSE DELAY TIME (x100ms)", 3 to "LED TYPE", 4 to "OVERLOAD VALUE",
            5 to "ACCESS CONTACT FIRE USED", 6 to "OPERATION SENSOR HOLD", 7 to "STATUS AUTO SEND",
            8 to "ACCESS CONTACT FIRE TIME", 9 to "TAIL GATING ALARM TIME", 10 to "TAIL GATING RELAY TIME",
        )
        val FUNCTION_LIMITS: Map<Int, Int> = mapOf(1 to 3, 2 to 250, 3 to 2, 4 to 250, 5 to 1, 6 to 2, 7 to 1, 8 to 250, 9 to 250, 10 to 250)
    }
}

/** 장비 설정·모터 현재값 읽기와 NC/NO·서보·기능 변경. 읽기 결과는 응답이 도착한 뒤 화면에 보인다. */
@Controller
@RequestMapping("/gates/details/{dtlId}/device")
class DeviceConfigController(
    private val controlService: GateControlService,
    private val replyService: DeviceReplyService,
    private val menuProvider: MenuProvider,
) {
    @GetMapping
    fun view(
        @PathVariable dtlId: Long,
        @RequestParam(required = false) block: Block?,
        @RequestParam(required = false) since: Long?,
        model: Model,
    ): String {
        val gate = controlService.findDetailOrNull(dtlId) ?: return "redirect:/gates/details"
        model.addAttribute("menu", menuProvider.menu())
        model.addAttribute("pageTitle", "장비 설정")
        model.addAttribute("gate", gate)
        model.addAttribute("blocks", Block.entries)
        model.addAttribute("servoItems", DeviceReplyService.SERVO_ITEMS)
        model.addAttribute("functionItems", DeviceReplyService.FUNCTION_ITEMS)
        if (block != null && since != null) {
            model.addAttribute("readBlock", block)
            model.addAttribute("values", replyService.read(gate.dtlIp, gate.dtlLaneNo, block, since))
        }
        return "gates/device-config"
    }

    @PostMapping("/read")
    fun read(
        @PathVariable dtlId: Long,
        @RequestParam block: Block,
        authentication: Authentication?,
        redirectAttributes: RedirectAttributes,
    ): String {
        val since = replyService.latestAckId()
        val sent = controlService.sendPacket(dtlId, "DEV_REQ", user(authentication)) { DeviceConfigCodec.buildQuery(block, it.dtlLaneNo) }
        if (!sent) return "redirect:/gates/details"
        redirectAttributes.addFlashAttribute("message", "${block.label} 조회 요청을 보냈습니다.")
        return "redirect:/gates/details/$dtlId/device?block=$block&since=$since"
    }

    @PostMapping("/ncno")
    fun ncNo(@PathVariable dtlId: Long, @RequestParam normallyOpen: Boolean, authentication: Authentication?, redirect: RedirectAttributes): String =
        send(dtlId, "NONC_SET", authentication, redirect) { DeviceConfigCodec.buildNcNo(it, normallyOpen) }

    @PostMapping("/servo")
    fun servo(
        @PathVariable dtlId: Long,
        @RequestParam motor: Int,
        @RequestParam type: Int,
        @RequestParam value: Int,
        authentication: Authentication?,
        redirect: RedirectAttributes,
    ): String = send(dtlId, "SERVO_SET", authentication, redirect) {
        require(type in DeviceReplyService.SERVO_ITEMS) { "선택할 수 없는 서보 항목입니다." }
        DeviceConfigCodec.buildServo(it, motor, type, value)
    }

    @PostMapping("/function")
    fun function(
        @PathVariable dtlId: Long,
        @RequestParam type: Int,
        @RequestParam value: Int,
        authentication: Authentication?,
        redirect: RedirectAttributes,
    ): String = send(dtlId, "FUNC_SET", authentication, redirect) {
        val limit = DeviceReplyService.FUNCTION_LIMITS[type]
        require(limit != null && value in 0..limit) { "값은 0~$limit 범위여야 합니다." }
        DeviceConfigCodec.buildFunction(it, type, value)
    }

    @PostMapping("/name")
    fun name(@PathVariable dtlId: Long, @RequestParam name: String, authentication: Authentication?, redirect: RedirectAttributes): String =
        send(dtlId, "FUNC_SET", authentication, redirect) { DeviceConfigCodec.buildFunctionName(it, name) }

    private fun send(
        dtlId: Long,
        typeCd: String,
        authentication: Authentication?,
        redirect: RedirectAttributes,
        packet: (laneNo: Int) -> ByteArray,
    ): String {
        try {
            val sent = controlService.sendPacket(dtlId, typeCd, user(authentication)) { packet(it.dtlLaneNo) }
            if (!sent) return "redirect:/gates/details"
            redirect.addFlashAttribute("message", "설정 명령을 전송 대기열에 등록했습니다.")
        } catch (ex: IllegalArgumentException) {
            redirect.addFlashAttribute("errorMessage", ex.message)
        }
        return "redirect:/gates/details/$dtlId/device"
    }

    private fun user(authentication: Authentication?): String = authentication?.name ?: "system"
}
