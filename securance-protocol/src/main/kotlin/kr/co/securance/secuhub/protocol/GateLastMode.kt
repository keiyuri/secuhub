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

    /** 제어 본문에 모드를 채운다. 이어받지 않는 값은 본문을 그대로 둔다. */
    fun applyTo(body: ByteArray) {
        if (userMode in PRESERVED_USER_MODES) {
            body[SpeedGateProtocolConstants.ControlBodyOffset.CONTROL_MODE] = userMode.toByte()
        }
        if (securityMode in SECURITY_MODES) {
            body[SpeedGateProtocolConstants.ControlBodyOffset.SECURITY_MODE] = securityMode.toByte()
        }
    }

    private companion object {
        /**
         * 카드가 필요하거나 닫힌 모드만 이어받는다. 프리·개방 계열까지 이어받으면 오래된 보고 하나로
         * 게이트가 열린 채 굳을 수 있어 Normal로 보낸다.
         */
        val PRESERVED_USER_MODES = setOf(0x01, 0x06, 0x07, 0x08)

        /** 4는 문서에 없지만 현장 장비가 계속 보고하는 값이라 함께 이어받는다. */
        val SECURITY_MODES = 0x01..0x04
    }
}
