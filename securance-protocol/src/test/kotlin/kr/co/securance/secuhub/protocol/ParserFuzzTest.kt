package kr.co.securance.secuhub.protocol

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * 체크섬이 맞는 이상 프레임(길이·개수 필드 변조)을 파서에 넣어 예외가 새지 않는지 본다. 파서 예외는 그 패킷의
 * 저장과 ACK 회신을 함께 빠뜨린다. 난수 씨앗을 고정해 실패를 재현할 수 있다.
 */
class ParserFuzzTest {

    private val header = SpeedGateProtocolConstants.HeaderOffset
    private val objects = byteArrayOf(0x4D, 0x61, 0x4C, 0x4B, 0x46, 0x47, 0x4F, 0x48, 0x54, 0x55)

    private fun nextFrame(rnd: Random): ByteArray {
        val size = if (rnd.nextInt(4) == 0) rnd.nextInt(MIN, 80) else rnd.nextInt(MIN, 1200)
        val body = ByteArray(size - SpeedGateProtocolConstants.TAIL_LENGTH)
        if (rnd.nextInt(3) != 0) rnd.nextBytes(body)
        body[0] = SpeedGateProtocolConstants.STX
        body[1] = (size shr 8).toByte()
        body[2] = size.toByte()
        body[header.COMMAND1] = rnd.nextInt(5, 9).toByte()
        body[header.COMMAND2] = rnd.nextInt(2, 4).toByte()
        body[header.OBJECT_CODE] = objects[rnd.nextInt(objects.size)]
        if (rnd.nextBoolean()) body[header.DATA_INFO_LENGTH] = 0x2D
        if (rnd.nextBoolean()) {
            body[header.DATA_COUNT] = 0
            body[header.DATA_COUNT + 1] = rnd.nextInt(0, 9).toByte()
        }
        return body + SpeedGatePacketCodec.buildTail(body)
    }

    @Test
    fun `파서는 이상 프레임에도 예외를 던지지 않는다`() {
        val rnd = Random(20261224)
        val codec = SpeedFlapGateProtocolCodec()
        val failures = sortedMapOf<String, String>()
        fun check(name: String, frame: ByteArray, block: () -> Unit) {
            runCatching(block).onFailure { failures.putIfAbsent(name, "len=${frame.size}: $it") }
        }
        repeat(ROUNDS) {
            val frame = nextFrame(rnd)
            val offset = rnd.nextInt(-1, frame.size + 100)
            check("decode", frame) { codec.decode(frame) }
            check("analyze", frame) { GateStatusAnalyzer.analyze(frame) }
            check("analyzeLane", frame) { GateStatusAnalyzer.analyzeLane(frame, offset.coerceAtLeast(0)) }
            check("laneOffsetsOf", frame) {
                PacketDiffer.laneOffsetsOf(frame).values.forEach {
                    PacketDiffer.isLaneConnected(frame, it)
                    GateStatusAnalyzer.classify(frame, it)
                }
            }
            check("laneCountOf", frame) { PacketDiffer.laneCountOf(frame) }
            check("parseReply", frame) { DeviceConfigCodec.parseReply(frame) }
            check("decodeAll", frame) { LogEventCodec.decodeAll(frame, rnd.nextInt(0, 70_000)) }
        }
        assertEquals(emptyMap(), failures.toMap())
    }

    @Test
    fun `어떻게 잘려 도착해도 조립한 패킷은 같다`() {
        val rnd = Random(20261225)
        repeat(500) {
            val frames = List(rnd.nextInt(1, 6)) { nextFrame(rnd) }
            val stream = frames.fold(ByteArray(0), ByteArray::plus)
            val reassembler = SpeedGatePacketReassembler()
            val out = mutableListOf<ByteArray>()
            var at = 0
            while (at < stream.size) {
                val end = minOf(stream.size, at + rnd.nextInt(1, 400))
                out += reassembler.append(stream.copyOfRange(at, end))
                at = end
            }
            assertEquals(frames.size, out.size)
            frames.zip(out).forEach { (expected, actual) -> assertContentEquals(expected, actual) }
        }
    }

    private companion object {
        const val ROUNDS = 20_000
        const val MIN = 31
    }
}
