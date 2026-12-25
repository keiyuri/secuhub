package kr.co.securance.secuhub.protocol

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OutgoingFrameValidatorTest {

    private fun control(laneNo: Int = 3) = SpeedGatePacketCodec.buildControlCommand(laneNo, SpeedGateControlCommand.OPEN)

    private fun ByteArray.with(index: Int, value: Int) = copyOf().also { it[index] = value.toByte() }

    @Test
    fun `이 앱이 만드는 명령은 모두 통과한다`() {
        val motor = GateControlCommandBuilder.MotorParams()
        val frames = mapOf(
            "제어" to control(),
            "모드변경" to GateControlCommandBuilder.buildModeChangeCommand(3, "CCLM"),
            "모터" to GateControlCommandBuilder.buildMotorSetupCommand(3, motor, motor),
            "타임존" to GateControlCommandBuilder.buildTimeSyncCommand(ByteArray(26)),
            "고속 게이트 모터 조회" to FastGateMotorCodec.buildRequestCommand(listOf(1, 2)),
            "서보" to DeviceConfigCodec.buildServo(3, 1, 1, 1),
            "NC/NO" to DeviceConfigCodec.buildNcNo(3, true),
            "기능" to DeviceConfigCodec.buildFunction(3, 1, 1),
            "기능 이름" to DeviceConfigCodec.buildFunctionName(3, "A"),
            "로그 요청" to DeviceConfigCodec.buildLogRequest(),
        ) + DeviceConfigCodec.Block.entries.associate { "조회 $it" to DeviceConfigCodec.buildQuery(it, 3) }

        for ((name, frame) in frames) assertNull(OutgoingFrameValidator.rejectReason(frame, 3), name)
    }

    @Test
    fun `프레임 규칙을 어기면 거부한다`() {
        val frame = control()
        val broken = mapOf(
            "빈 데이터" to ByteArray(0),
            "최소 길이 미만" to frame.copyOf(30),
            "시작 바이트" to frame.with(0, 0x5B),
            "길이 불일치" to frame + 0,
            "고정 바이트" to frame.with(frame.size - 2, 0),
            "끝 바이트" to frame.with(frame.size - 1, 0),
            "명령 코드" to frame.with(SpeedGateProtocolConstants.HeaderOffset.COMMAND1, 0x09),
        )

        for ((name, bytes) in broken) assertNotNull(OutgoingFrameValidator.rejectReason(bytes, 3), name)
    }

    @Test
    fun `설정을 쓰는 명령이 다른 레인을 가리키면 거부한다`() {
        val motor = GateControlCommandBuilder.MotorParams()

        assertNotNull(OutgoingFrameValidator.rejectReason(control(laneNo = 1), 3))
        assertNotNull(OutgoingFrameValidator.rejectReason(GateControlCommandBuilder.buildMotorSetupCommand(1, motor, motor), 3))
        assertNotNull(OutgoingFrameValidator.rejectReason(DeviceConfigCodec.buildNcNo(1, true), 3))
    }

    @Test
    fun `레인별 스케줄 명령도 다른 레인을 가리키면 거부한다`() {
        val objects = mapOf(
            SpeedGateProtocolConstants.ObjectCode.DAILY_SCHEDULE to 52,
            SpeedGateProtocolConstants.ObjectCode.TIME_ZONE_MODE_MULTI to 25,
        )
        for ((objectCode, length) in objects) {
            val frame = SpeedGatePacketCodec.buildPacket(
                address = SpeedGatePacketCodec.ZERO_ADDRESS,
                command1 = SpeedGateProtocolConstants.Command1.SEND_DATA,
                command2 = SpeedGateProtocolConstants.Command2.WRITE,
                objectCode = objectCode,
                dataInfoLength = 0,
                dataCount = 1,
                dataLength = length,
                payload = ByteArray(length).also { it[0] = 1 },
            )

            assertNull(OutgoingFrameValidator.rejectReason(frame, 1))
            assertNotNull(OutgoingFrameValidator.rejectReason(frame, 3))
        }
    }
}
