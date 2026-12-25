package kr.co.securance.secuhub.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DeviceConfigCodecTest {
    private val block = DeviceConfigCodec.Block.SERVO

    @Test
    fun `조회 요청은 06 02 와 레인 1바이트의 32바이트 프레임이다`() {
        val packet = DeviceConfigCodec.buildQuery(block, 2)

        assertEquals(32, packet.size)
        assertContentEquals(byteArrayOf(0x06, 0x02, 0x46), packet.copyOfRange(19, 22))
        assertEquals(2, packet[27].toInt())
    }

    @Test
    fun `서보 변경은 레인 모터 항목 값 순서다`() {
        val packet = DeviceConfigCodec.buildServo(1, 2, 17, 200)

        assertContentEquals(byteArrayOf(0x05, 0x03, 0x46), packet.copyOfRange(19, 22))
        assertContentEquals(byteArrayOf(1, 2, 17, 200.toByte()), packet.copyOfRange(27, 31))
        assertFailsWith<IllegalArgumentException> { DeviceConfigCodec.buildServo(1, 3, 1, 1) }
        assertFailsWith<IllegalArgumentException> { DeviceConfigCodec.buildFunctionName(1, "가") }
    }

    @Test
    fun `조회 응답에서 레코드를 잘라낸다`() {
        val record = ByteArray(block.recordLength) { it.toByte() }
        val reply = SpeedGatePacketCodec.buildPacket(
            address = SpeedGatePacketCodec.ZERO_ADDRESS,
            command1 = SpeedGateProtocolConstants.Command1.REQUEST_ACK,
            command2 = SpeedGateProtocolConstants.Command2.READ,
            objectCode = block.objectCode,
            dataInfoLength = 0,
            dataCount = 1,
            dataLength = block.recordLength,
            payload = record,
        )

        val (parsed, records) = DeviceConfigCodec.parseReply(reply)!!
        assertEquals(block, parsed)
        assertContentEquals(record, records.single())
        assertNull(DeviceConfigCodec.parseReply(DeviceConfigCodec.buildQuery(block, 1)))
        assertNull(DeviceConfigCodec.parseReply(reply.copyOfRange(0, 40)))
    }

    /** 운영 테스트 DB에 남은 실제 송신 원문(2026-12, `tb_data_snd`)과 CRC까지 같아야 한다. */
    @Test
    fun `조회 요청과 NC NO 변경 프레임은 실제 송신 원문과 같다`() {
        val head = "02-00-20-04-80-40-00-00-00-00-00-00-00-00-00-00-00-00-00-06-02"
        val queries = mapOf(
            DeviceConfigCodec.Block.SETTING to "$head-4C-00-00-01-00-01-01-AF-3D-08-03",
            DeviceConfigCodec.Block.SERVO to "$head-46-00-00-01-00-01-01-A5-37-08-03",
            DeviceConfigCodec.Block.NCNO to "$head-4F-00-00-01-00-01-01-AC-40-08-03",
        )
        queries.forEach { (block, raw) -> assertContentEquals(bytes(raw), DeviceConfigCodec.buildQuery(block, 1)) }

        val write = "02-00-21-04-80-40-00-00-00-00-00-00-00-00-00-00-00-00-00-05-03-4F-00-00-01-00-02"
        assertContentEquals(bytes("$write-01-01-AD-43-08-03"), DeviceConfigCodec.buildNcNo(1, true))
        assertContentEquals(bytes("$write-01-00-AC-42-08-03"), DeviceConfigCodec.buildNcNo(1, false))
    }

    /** 실장비 서보 조회 응답(`tb_data_rcv_ack`). */
    @Test
    fun `실장비 서보 응답은 57바이트 레코드 1건으로 해석한다`() {
        val raw = "02-00-58-04-00-00-FF-FF-FF-FF-00-00-00-00-FF-FF-01-FF-00-08-02-46-00-00-01-00-39-" +
            "01-19-41-11-96-1E-00-64-14-19-16-64-1E-00-96-00-00-00-00-00-00-00-00-00-00-00-00-00-00-" +
            "0F-5F-32-96-32-00-4B-1E-32-14-96-32-00-4B-00-00-00-00-00-00-00-00-00-00-00-00-00-00-DD-EB-08-03"

        val (block, records) = DeviceConfigCodec.parseReply(bytes(raw))!!

        assertEquals(DeviceConfigCodec.Block.SERVO, block)
        val record = records.single()
        assertEquals(1, record[0].toInt())
        assertEquals(0x19, record[1].toInt()) // MAIN 항목 1
        assertEquals(0x0F, record[29].toInt()) // SUB 항목 1
    }

    private fun bytes(hex: String): ByteArray = hex.split("-").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `빈 이름은 장치의 이름을 지우므로 만들지 않는다`() {
        assertFailsWith<IllegalArgumentException> { DeviceConfigCodec.buildFunctionName(1, "") }
        assertFailsWith<IllegalArgumentException> { DeviceConfigCodec.buildFunctionName(1, "   ") }
    }
}
