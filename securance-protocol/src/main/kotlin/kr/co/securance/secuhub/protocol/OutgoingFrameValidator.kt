package kr.co.securance.secuhub.protocol

import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants.Command1
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants.HeaderOffset
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants.ObjectCode

/**
 * `tb_data_snd`의 원시 프레임을 장비로 보내기 전에 검사한다. 이 표에는 원본 클라이언트도 행을 넣으므로
 * 이 앱의 빌더가 만든 프레임이라고 믿을 수 없다.
 *
 * XOR/SUM 바이트는 판정하지 않는다. 장비 옵션에 따라 쓰지 않을 수 있어 값이 달라도 정상일 수 있다.
 */
object OutgoingFrameValidator {

    /** 본문 첫 바이트가 레인 번호인 설정 명령. 타임존·휴일처럼 레인이 없는 명령은 넣지 않는다. */
    private val LANE_FIRST_OBJECTS = setOf(
        ObjectCode.GATE_SETTING,
        ObjectCode.GATE_MOTOR,
        ObjectCode.FAST_GATE_MOTOR,
        ObjectCode.SERVO_MOTOR,
        ObjectCode.GATE_FUNCTION,
        ObjectCode.NC_NO_MODE,
        ObjectCode.DAILY_SCHEDULE,
        ObjectCode.TIME_ZONE_MODE_MULTI,
    )

    /** @return 보내면 안 되는 이유. 보내도 되면 null. */
    fun rejectReason(frame: ByteArray, laneNo: Int): String? {
        if (frame.size < SpeedGateProtocolConstants.MIN_PACKET_LENGTH) return "길이가 너무 짧음(${frame.size}바이트)"
        if (frame[HeaderOffset.STX] != SpeedGateProtocolConstants.STX) return "시작 바이트가 다름"

        val declared = (unsigned(frame, HeaderOffset.PACKET_LENGTH) shl 8) or unsigned(frame, HeaderOffset.PACKET_LENGTH + 1)
        if (declared != frame.size) return "헤더의 길이($declared)와 실제 길이(${frame.size})가 다름"

        if (frame[frame.size - 2] != SpeedGateProtocolConstants.PACKET_CHECKSUM_FIXED ||
            frame[frame.size - 1] != SpeedGateProtocolConstants.ETX
        ) {
            return "끝 바이트가 다름"
        }

        val command = frame[HeaderOffset.COMMAND1]
        if (command !in Command1.SEND_DATA..Command1.REQUEST_ACK) return "알 수 없는 명령 코드($command)"

        // 예전 원본 클라이언트의 스케줄 화면은 한 레인의 프레임을 여러 레인 행에 복제해 넣었다. 그대로 보내면
        // 엉뚱한 레인이 움직이고 화면에는 지정한 레인이 바뀐 것으로 보인다.
        val laneOffset = SpeedGateProtocolConstants.HEADER_LENGTH + unsigned(frame, HeaderOffset.DATA_INFO_LENGTH)
        if (command == Command1.SEND_DATA && frame[HeaderOffset.OBJECT_CODE] in LANE_FIRST_OBJECTS) {
            if (laneOffset >= frame.size - SpeedGateProtocolConstants.TAIL_LENGTH) return "레인 번호가 없음"
            val frameLane = unsigned(frame, laneOffset)
            if (frameLane != laneNo) return "프레임의 레인($frameLane)이 대상 레인($laneNo)과 다름"
        }
        return null
    }

    private fun unsigned(frame: ByteArray, index: Int): Int = frame[index].toInt() and 0xFF
}
