package kr.co.securance.secuhub.protocol

/**
 * 장비가 마지막으로 보고한 운영·보안 모드. 리셋·예약 해제 패킷에 다시 싣는 데 쓴다.
 *
 * 두 명령은 모드를 바꾸는 명령이 아니지만 본문(Object L)에 "변화 없음" 값이 없어, 항상 Normal(`0x01`)을 보내면
 * 닫아 둔 게이트가 명령 한 번으로 카드 통행이 가능해진다. 이어받는 규칙은 GateControl(`GateModeSnapshot`)과 같다.
 */
data class GateLastMode(val userMode: Int, val securityMode: Int) {

    /** 장비가 0을 보고하면 닫힌 게이트인지 알 수 없으므로 모드를 모르는 것으로 다룬다. */
    val hasUserMode: Boolean get() = userMode != 0

    /** 카드 없이 지날 수 있는 모드인지. 잘못된 보고 하나로 열린 채 굳을 수 있어 유지할 때 확인을 받는다. */
    val isPassable: Boolean get() = userMode != 0 && userMode !in PRESERVED_USER_MODES

    /** 명령 코드. 모르는 값이면 null이다. */
    val userCode: String? get() = USER_CODES[userMode]
    val securityCode: String? get() = SECURITY_CODES[securityMode]

    /** 제어 본문에 모드를 채운다. 이어받지 않는 값은 본문을 그대로 둔다. */
    fun applyTo(body: ByteArray) {
        if (userMode in PRESERVED_USER_MODES) {
            body[SpeedGateProtocolConstants.ControlBodyOffset.CONTROL_MODE] = userMode.toByte()
        }
        if (securityMode in SECURITY_MODES) {
            body[SpeedGateProtocolConstants.ControlBodyOffset.SECURITY_MODE] = securityMode.toByte()
        }
    }

    companion object {
        /** 모드 변경·예약 적용에서 고르지 않은 칸의 코드. 본문에는 이 값이 없어 보낼 때 실제 모드로 바꾼다. */
        const val KEEP = "NA"

        // 명령 코드표([GateControlCommandBuilder.buildModeChangeCommand])의 역방향이다.
        private val USER_CODES = mapOf(
            0x01 to "CC", 0x02 to "CF", 0x03 to "FC", 0x04 to "FF", 0x05 to "OP", 0x06 to "CL",
            0x07 to "CX", 0x08 to "XC", 0x09 to "FX", 0x0A to "XF", 0x15 to "RP",
        )
        private val SECURITY_CODES = mapOf(0x01 to "LM", 0x02 to "MM", 0x03 to "HM", 0x04 to "HH")

        /**
         * 네 글자 모드 코드에서 고르지 않은 칸([KEEP])을 마지막 모드로 채운다. 운영 모드를 모르면 Normal, 보안 모드를
         * 모르면 [KEEP]으로 남는다. 리셋과 달리 프리·개방도 그대로 유지하므로 호출 전에 확인을 받아야 한다.
         */
        fun fill(modeCode: String, last: GateLastMode?): String {
            val user = modeCode.take(2)
            val security = modeCode.drop(2)
            return (if (user == KEEP) last?.userCode ?: "CC" else user) +
                (if (security == KEEP) last?.securityCode ?: KEEP else security)
        }

        /**
         * 카드가 필요하거나 닫힌 모드만 이어받는다. 프리·개방 계열까지 이어받으면 오래된 보고 하나로
         * 게이트가 열린 채 굳을 수 있어 Normal로 보낸다.
         */
        private val PRESERVED_USER_MODES = setOf(0x01, 0x06, 0x07, 0x08)

        /** 4(HighHigh)는 문서에 없지만 장비가 실제로 적용하는 값이라 함께 이어받는다. */
        private val SECURITY_MODES = 0x01..0x04
    }
}
