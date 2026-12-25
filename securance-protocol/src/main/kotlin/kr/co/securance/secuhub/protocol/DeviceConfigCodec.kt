package kr.co.securance.secuhub.protocol

/**
 * 장비 설정의 조회·변경 프레임과 조회 응답 해석. 배치는 SecurePro `GateConfigFrame`/`GateSettingFrame`/
 * `MotorSettingFrame`을 따른다(조회·NC/NO 변경 프레임과 서보·기능 응답
 * 길이는 실장비 기록과 일치, 나머지 항목별 오프셋은 미검증).
 */
object DeviceConfigCodec {
    enum class Block(val objectCode: Byte, val recordLength: Int, val label: String) {
        SETTING(0x4C, 93, "장비 설정"),
        MOTOR(0x4B, 17, "모터"),
        SERVO(0x46, 57, "서보"),
        NCNO(0x4F, 2, "NC/NO"),
        FUNCTION(0x47, 65, "게이트 기능"),
    }

    const val FUNCTION_NAME_TYPE = 11
    const val FUNCTION_NAME_LENGTH = 32

    fun buildQuery(block: Block, laneNo: Int): ByteArray =
        build(SpeedGateProtocolConstants.Command1.REQUEST_DATA, SpeedGateProtocolConstants.Command2.READ, block.objectCode, byteArrayOf(lane(laneNo)))

    /** [motor] 1=MAIN, 2=SUB. */
    fun buildServo(laneNo: Int, motor: Int, type: Int, value: Int): ByteArray {
        require(motor in 1..2) { "모터 구분은 1(MAIN) 또는 2(SUB)입니다: $motor" }
        require(type in 1..28) { "서보 항목은 1~28입니다: $type" }
        return write(Block.SERVO, byteArrayOf(lane(laneNo), motor.toByte(), type.toByte(), unsigned(value)))
    }

    fun buildNcNo(laneNo: Int, normallyOpen: Boolean): ByteArray =
        write(Block.NCNO, byteArrayOf(lane(laneNo), if (normallyOpen) 1 else 0))

    fun buildFunction(laneNo: Int, type: Int, value: Int): ByteArray {
        require(type in 1..10) { "기능 항목은 1~10입니다: $type" }
        return write(Block.FUNCTION, byteArrayOf(lane(laneNo), type.toByte(), unsigned(value)))
    }

    fun buildFunctionName(laneNo: Int, name: String): ByteArray {
        // 빈 이름은 0x00 32바이트로 나가 장치에 저장된 이름을 지운다.
        require(name.isNotBlank()) { "이름을 입력해 주세요." }
        require(name.length <= FUNCTION_NAME_LENGTH && name.all { it.code in 0x20..0x7E }) {
            "이름은 영문·숫자 ${FUNCTION_NAME_LENGTH}자 이하여야 합니다."
        }
        val data = ByteArray(2 + FUNCTION_NAME_LENGTH)
        data[0] = lane(laneNo)
        data[1] = FUNCTION_NAME_TYPE.toByte()
        name.toByteArray(Charsets.US_ASCII).copyInto(data, 2)
        return write(Block.FUNCTION, data)
    }

    /** 상태 패킷과 함께 오지 않는 게이트 로그를 달라고 요청한다(DataLength 0). */
    fun buildLogRequest(): ByteArray =
        build(SpeedGateProtocolConstants.Command1.REQUEST_DATA, SpeedGateProtocolConstants.Command2.READ, SpeedGateProtocolConstants.ObjectCode.GATE_LOG, ByteArray(0))

    /** 조회 응답(08/02)이면 블록과 레인별 레코드를 돌려준다. 다른 패킷이면 null. */
    fun parseReply(raw: ByteArray): Pair<Block, List<ByteArray>>? {
        val header = SpeedGateProtocolConstants.HeaderOffset
        if (raw.size < SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.TAIL_LENGTH) return null
        if (raw[header.COMMAND1] != SpeedGateProtocolConstants.Command1.REQUEST_ACK) return null
        if (raw[header.COMMAND2] != SpeedGateProtocolConstants.Command2.READ) return null
        val block = Block.entries.firstOrNull { it.objectCode == raw[header.OBJECT_CODE] } ?: return null
        val count = word(raw, header.DATA_COUNT)
        if (word(raw, header.DATA_LENGTH) != block.recordLength) return null
        val start = SpeedGateProtocolConstants.HEADER_LENGTH + (raw[header.DATA_INFO_LENGTH].toInt() and 0xFF)
        if (start + count * block.recordLength > raw.size - SpeedGateProtocolConstants.TAIL_LENGTH) return null
        return block to (0 until count).map { index ->
            val from = start + index * block.recordLength
            raw.copyOfRange(from, from + block.recordLength)
        }
    }

    private fun word(raw: ByteArray, offset: Int): Int =
        ((raw[offset].toInt() and 0xFF) shl 8) or (raw[offset + 1].toInt() and 0xFF)

    private fun lane(laneNo: Int): Byte {
        require(laneNo in 1..255) { "레인 번호는 1~255입니다: $laneNo" }
        return laneNo.toByte()
    }

    private fun unsigned(value: Int): Byte {
        require(value in 0..255) { "값은 0~255입니다: $value" }
        return value.toByte()
    }

    private fun write(block: Block, data: ByteArray): ByteArray =
        build(SpeedGateProtocolConstants.Command1.SEND_DATA, SpeedGateProtocolConstants.Command2.WRITE, block.objectCode, data)

    private fun build(command1: Byte, command2: Byte, objectCode: Byte, data: ByteArray): ByteArray =
        SpeedGatePacketCodec.buildPacket(
            address = SpeedGatePacketCodec.ZERO_ADDRESS,
            command1 = command1,
            command2 = command2,
            objectCode = objectCode,
            dataInfoLength = 0,
            dataCount = if (data.isEmpty()) 0 else 1,
            dataLength = data.size,
            payload = data,
        )
}
