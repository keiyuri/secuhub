package kr.co.securance.secuhub.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PacketDifferTest {

    /** DataInfo(45) + laneCount*Status(74)로 구성된 가상의 GATE_STATUS 응답 패킷을 만든다(Tail 포함). */
    private fun fakeStatusPacket(laneCount: Int, sensorByteAt: (lane: Int) -> Byte): ByteArray {
        val address = SpeedGatePacketCodec.buildAddress(comSlot = 1, controller = 1, deviceNumber = 1)
        val dataInfo = ByteArray(SpeedGateProtocolConstants.DATA_INFO_LENGTH)
        dataInfo[dataInfo.size - 1] = laneCount.toByte() // LOCAL GATE LANE COUNT (DataInfo 마지막 바이트)

        val laneBlocks = ByteArray(laneCount * SpeedGateProtocolConstants.STATUS_DATA_LENGTH)
        for (lane in 1..laneCount) {
            val offset = (lane - 1) * SpeedGateProtocolConstants.STATUS_DATA_LENGTH
            laneBlocks[offset] = lane.toByte() // GATE LANE NUMBER
            laneBlocks[offset + 10] = sensorByteAt(lane) // 센서 구간(오프셋 10부터) 첫 바이트
        }

        return SpeedGatePacketCodec.buildPacket(
            address = address,
            command1 = SpeedGateProtocolConstants.Command1.REQUEST_ACK,
            command2 = SpeedGateProtocolConstants.Command2.READ,
            objectCode = SpeedGateProtocolConstants.ObjectCode.GATE_STATUS,
            dataInfoLength = SpeedGateProtocolConstants.DATA_INFO_LENGTH,
            dataCount = laneCount,
            dataLength = SpeedGateProtocolConstants.STATUS_DATA_LENGTH,
            payload = dataInfo + laneBlocks,
        )
    }

    /** [laneCount]개 레인 중 1번 레인의 [offsetInLane] 위치 바이트만 [value]로 세팅한 패킷을 만든다. */
    private fun packetWithLaneByte(laneCount: Int, offsetInLane: Int, value: Byte): ByteArray {
        val packet = fakeStatusPacket(laneCount) { 0x01 }
        val statusStart = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
        packet[statusStart + offsetInLane] = value
        // 본문을 고쳤으니 Tail의 XOR/SUM도 다시 계산한다(실제 장비가 보내는 패킷과 동일한 상태로 맞춤).
        val bodyEnd = packet.size - SpeedGateProtocolConstants.TAIL_LENGTH
        val (xor, sum) = SpeedGatePacketCodec.computeChecksum(packet.copyOfRange(0, bodyEnd))
        packet[bodyEnd] = xor
        packet[bodyEnd + 1] = sum
        return packet
    }

    @Test
    fun `모터 부하(70~71)만 바뀌면 변경으로 보지 않는다`() {
        // 모터 부하는 매 패킷 요동치는 아날로그 값이라 레거시와 동일하게 변경 판정에서 제외한다.
        val previous = fakeStatusPacket(laneCount = 1) { 0x01 }
        val current = packetWithLaneByte(laneCount = 1, offsetInLane = 70, value = 0x7F)

        val result = PacketDiffer.diff(previous, current)

        assertFalse(result.laneChanges[0].operationStatusChanged)
        assertFalse(result.tailChanged) // 체크섬(XOR/SUM)이 달라져도 tailChanged는 켜지지 않아야 한다
        assertFalse(result.anyChanged)
    }

    @Test
    fun `게이트 동작상태2(72~73)가 바뀌면 변경으로 판단한다`() {
        val previous = fakeStatusPacket(laneCount = 1) { 0x01 }
        val current = packetWithLaneByte(laneCount = 1, offsetInLane = 72, value = 0x05)

        val result = PacketDiffer.diff(previous, current)

        assertTrue(result.laneChanges[0].operationStatusChanged)
        assertTrue(result.anyChanged)
    }

    @Test
    fun `최초 패킷(previous=null)은 전체가 변경된 것으로 간주한다`() {
        val current = fakeStatusPacket(laneCount = 2) { 0x01 }
        val result = PacketDiffer.diff(previous = null, current = current)

        assertTrue(result.isFirstPacket)
        assertTrue(result.anyChanged)
        assertEquals(2, result.laneChanges.size)
        assertTrue(result.laneChanges.all { it.anyChanged })
    }

    @Test
    fun `동일한 패킷은 변경 없음으로 판단한다`() {
        val packet = fakeStatusPacket(laneCount = 3) { 0x01 }
        val result = PacketDiffer.diff(previous = packet, current = packet.copyOf())

        assertFalse(result.anyChanged)
        assertTrue(result.laneChanges.all { !it.anyChanged })
    }

    // ── 레인 연결 여부 판정(레거시 ClsPacketAnalyzer.IsNotConnected 이식) ──────────────

    /** 레인 블록이 전부 0인(레인 번호만 세팅된) 패킷 — 실제 장비가 물려 있지 않은 슬롯. */
    private fun packetWithEmptyLanes(laneCount: Int): ByteArray = fakeStatusPacket(laneCount) { 0x00 }

    @Test
    fun `레인 블록이 전부 0이면 미연결로 판정한다`() {
        val packet = packetWithEmptyLanes(laneCount = 2)

        val states = PacketDiffer.laneConnectionStates(packet)

        assertEquals(mapOf(1 to false, 2 to false), states)
    }

    @Test
    fun `레인 블록에 정상 값이 있으면 연결로 판정한다`() {
        // 센서 구간(오프셋 10)에 값이 들어 있으면 살아있는 장비다.
        val packet = fakeStatusPacket(laneCount = 2) { 0x01 }

        val states = PacketDiffer.laneConnectionStates(packet)

        assertEquals(mapOf(1 to true, 2 to true), states)
    }

    @Test
    fun `에러코드(41)가 3 이상이고 나머지가 0이면 미연결로 판정한다`() {
        val packet = packetWithEmptyLanes(laneCount = 1)
        val statusStart = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
        packet[statusStart + 41] = 0x03

        assertFalse(PacketDiffer.isLaneConnected(packet, statusStart))
        assertEquals(mapOf(1 to false), PacketDiffer.laneConnectionStates(packet))
    }

    @Test
    fun `에러코드(41)가 1이나 2이고 나머지가 0이면 연결로 판정한다`() {
        val statusStart = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
        for (errorCode in listOf(0x01.toByte(), 0x02.toByte())) {
            val packet = packetWithEmptyLanes(laneCount = 1)
            packet[statusStart + 41] = errorCode
            assertTrue(PacketDiffer.isLaneConnected(packet, statusStart), "errorCode=$errorCode")
        }
    }

    @Test
    fun `레인 번호가 0인 빈 슬롯은 판정 대상에서 제외한다`() {
        val packet = fakeStatusPacket(laneCount = 2) { 0x01 }
        val statusStart = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH
        // 2번 레인 블록의 레인 번호를 0으로 만들어 빈 슬롯으로 위장한다.
        packet[statusStart + SpeedGateProtocolConstants.STATUS_DATA_LENGTH] = 0x00

        val states = PacketDiffer.laneConnectionStates(packet)

        assertEquals(mapOf(1 to true), states)
    }

    @Test
    fun `한 패킷 안에서 레인별로 연결 여부가 갈릴 수 있다`() {
        // 1번 레인만 값이 있고 2번 레인은 전부 0인 상황.
        val packet = fakeStatusPacket(laneCount = 2) { lane -> if (lane == 1) 0x01 else 0x00 }

        assertEquals(mapOf(1 to true, 2 to false), PacketDiffer.laneConnectionStates(packet))
    }

    @Test
    fun `블록 범위를 벗어난 오프셋은 연결로 간주한다`() {
        val packet = fakeStatusPacket(laneCount = 1) { 0x01 }

        // 판정 불능일 때 멀쩡한 장비를 오프라인으로 기록하지 않기 위한 보수적 기본값.
        assertTrue(PacketDiffer.isLaneConnected(packet, packet.size - 1))
        assertTrue(PacketDiffer.isLaneConnected(packet, -1))
    }

    @Test
    fun `특정 레인의 센서 바이트만 바뀌면 해당 레인만 변경으로 표시한다`() {
        val previous = fakeStatusPacket(laneCount = 3) { 0x01 }
        val current = fakeStatusPacket(laneCount = 3) { lane -> if (lane == 2) 0x02 else 0x01 }

        val result = PacketDiffer.diff(previous, current)

        assertTrue(result.anyChanged)
        assertFalse(result.laneChanges[0].anyChanged) // lane 1
        assertTrue(result.laneChanges[1].sensorChanged) // lane 2
        assertFalse(result.laneChanges[2].anyChanged) // lane 3
    }
}
