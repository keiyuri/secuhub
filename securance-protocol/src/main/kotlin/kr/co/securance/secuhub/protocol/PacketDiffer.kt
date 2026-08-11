package kr.co.securance.secuhub.protocol

/**
 * 이전/현재 상태 패킷(Object Code = `GATE_STATUS` 0x4D)을 영역별로 비교해 변경 여부를 판단한다.
 *
 * 레거시 `ClsPacketAnalyzer.AnalyzePacketChanges`에 대응한다. 변경이 없으면 ACK만 보내고
 * DB 쓰기를 생략하는 최적화(계획서 3.4/3.5절)의 기반이 되는 순수 함수 — 부작용 없음, 테스트 용이.
 *
 * 레인(Lane) 상태 블록은 74바이트이며, 문서/레거시 분석에서 확인된 하위 구간은 다음과 같다
 * (블록 시작 오프셋 기준 상대 위치):
 * `[0..1]` 레인번호/타입, `[2..5]` 모드/보안/시간/유저카운트, `[6..9]` 총 카운트,
 * `[10..41]` 센서, `[42..49]` 출력, `[50..53]` 모터, `[54..57]` Master-In,
 * `[58..69]` 게이트 동작상태1, `[70..71]` 모터 부하, `[72..73]` 게이트 동작상태2.
 *
 * 단, `[70..71]` 모터 부하와 Tail의 앞 2바이트(XOR/SUM 체크섬)는 변경 판정에서 제외한다 —
 * 각각 "항상 요동치는 아날로그 값"과 "본문에서 파생되는 값"이라 포함하면 변경 판정이 항상 참이 된다
 * (레거시와 동일한 규칙).
 */
object PacketDiffer {

    /** 레인 1개(74바이트 상태 블록) 안에서 어떤 하위 구간이 바뀌었는지 나타낸다. */
    data class LaneStatusChange(
        val laneNumber: Int,
        val basicChanged: Boolean,
        val sensorChanged: Boolean,
        val outputChanged: Boolean,
        val motorChanged: Boolean,
        val masterInChanged: Boolean,
        val operationStatusChanged: Boolean,
    ) {
        val anyChanged: Boolean
            get() = basicChanged || sensorChanged || outputChanged || motorChanged || masterInChanged || operationStatusChanged
    }

    /** 패킷 전체 비교 결과. */
    data class PacketChangeState(
        val isFirstPacket: Boolean,
        val headerChanged: Boolean,
        val infoChanged: Boolean,
        val laneChanges: List<LaneStatusChange>,
        val tailChanged: Boolean,
    ) {
        /** 하나라도 바뀐 부분이 있으면 true — DB 쓰기 여부 판단에 사용. */
        val anyChanged: Boolean
            get() = isFirstPacket || headerChanged || infoChanged || tailChanged || laneChanges.any { it.anyChanged }
    }

    private const val LANE_COUNT_OFFSET = SpeedGateProtocolConstants.HEADER_LENGTH + 44 // Header(27)+DataInfo(45)-1
    private const val STATUS_BLOCK_START = SpeedGateProtocolConstants.HEADER_LENGTH + SpeedGateProtocolConstants.DATA_INFO_LENGTH

    /**
     * [previous]가 null이면(최초 수신) 전체를 "변경됨"으로 간주한다.
     * 두 패킷 모두 `GATE_STATUS`(0x4D) 응답 패킷이라고 가정한다.
     */
    fun diff(previous: ByteArray?, current: ByteArray): PacketChangeState {
        if (previous == null) {
            val laneCount = laneCountOf(current)
            return PacketChangeState(
                isFirstPacket = true,
                headerChanged = true,
                infoChanged = true,
                laneChanges = (1..laneCount).map { lane ->
                    LaneStatusChange(lane, true, true, true, true, true, true)
                },
                tailChanged = true,
            )
        }

        val headerChanged = !regionEquals(previous, current, 0, SpeedGateProtocolConstants.HEADER_LENGTH)
        val infoChanged = !regionEquals(
            previous, current,
            SpeedGateProtocolConstants.HEADER_LENGTH,
            SpeedGateProtocolConstants.DATA_INFO_LENGTH,
        )

        val laneCount = minOf(laneCountOf(previous), laneCountOf(current))
        val laneChanges = (0 until laneCount).map { idx ->
            val offset = STATUS_BLOCK_START + idx * SpeedGateProtocolConstants.STATUS_DATA_LENGTH
            diffLane(previous, current, offset, laneNumber = idx + 1)
        }

        // Tail(4) = [XOR, SUM, 0x08(고정), ETX(고정)].
        // 앞 2바이트(XOR/SUM)는 나머지 전 구간에서 파생되는 값이라 "본문이 바뀌면 무조건 함께 바뀐다".
        // 이를 비교에 포함하면 tailChanged가 다른 구간의 변경을 그대로 복제하는 무의미한 플래그가 되므로,
        // 레거시 `ClsPacketAnalyzer.AnalyzePacketChanges`와 동일하게 고정 2바이트(0x08, ETX)만 비교한다.
        val tailFixedLength = 2
        val tailChanged = !regionEquals(
            previous, current,
            previous.size - tailFixedLength,
            tailFixedLength,
            currentOffset = current.size - tailFixedLength,
        )

        return PacketChangeState(
            isFirstPacket = false,
            headerChanged = headerChanged,
            infoChanged = infoChanged,
            laneChanges = laneChanges,
            tailChanged = tailChanged,
        )
    }

    /**
     * 각 레인 상태 블록의 `GATE LANE NUMBER` 필드(블록 오프셋 0)를 읽어 실제 레인 번호 목록을 만든다.
     * `GateConnectionState.replaceLaneNumbers`(계획서 3.2절, `0x4D` 패킷의 authoritative 갱신)에 쓰인다.
     */
    fun laneNumbersOf(packet: ByteArray): List<Int> {
        val count = laneCountOf(packet)
        return (0 until count).mapNotNull { idx ->
            val offset = STATUS_BLOCK_START + idx * SpeedGateProtocolConstants.STATUS_DATA_LENGTH
            if (offset >= packet.size) null else packet[offset].toInt() and 0xFF
        }
    }

    /**
     * 각 레인의 **연결 여부**를 `레인번호 → online` 맵으로 돌려준다.
     *
     * 레거시 `SR_Speed_Server/SpeedServer.cs`의 다중 레인 처리부와 동일하게, 레인 번호가 0인
     * 블록은 "빈 슬롯"으로 보고 결과에서 제외한다. 판정 자체는 [isLaneConnected]에 위임한다.
     */
    fun laneConnectionStates(packet: ByteArray): Map<Int, Boolean> {
        val count = laneCountOf(packet)
        val result = LinkedHashMap<Int, Boolean>()
        for (idx in 0 until count) {
            val offset = STATUS_BLOCK_START + idx * SpeedGateProtocolConstants.STATUS_DATA_LENGTH
            if (offset + SpeedGateProtocolConstants.STATUS_DATA_LENGTH > packet.size) break
            val laneNumber = packet[offset].toInt() and 0xFF
            if (laneNumber == 0) continue // 유효하지 않은 빈 슬롯 — 레거시와 동일하게 건너뜀
            result[laneNumber] = isLaneConnected(packet, offset)
        }
        return result
    }

    /**
     * 레인 상태 블록(74바이트) 하나를 보고 해당 레인이 **연결되어 있는지**를 판정한다.
     *
     * 레거시 `ClsPacketAnalyzer.IsNotConnected`의 역(逆) — 즉 `!IsNotConnected`에 해당한다.
     * 상태 패킷에 블록이 존재한다는 사실만으로 online을 단정하면, 컨트롤러가 자리만 잡아 두고
     * 실제 장비가 물려 있지 않은 레인까지 온라인으로 기록된다.
     *
     * 판정 규칙(블록 시작 기준 상대 오프셋):
     * - `[0]`은 레인 번호, `[41]`은 에러 코드라 "값이 0인가" 판정에서 제외한다.
     * - 나머지 72바이트(`[1..40]` + `[42..73]`) 중 하나라도 0이 아니면 → **연결**.
     * - 그 72바이트가 전부 0일 때:
     *   - `[41] == 0` (블록 전체가 사실상 0) → 미연결
     *   - `[41] >= 3` (에러 코드가 FAIL 이상) → 미연결
     *   - `[41]`이 1 또는 2(SUCCESS/RESEND) → 연결로 간주
     *
     * 블록 범위를 벗어나는 등 판정할 수 없는 입력은 레거시와 동일하게 **연결(true)** 로 본다 —
     * 판정 불능 때문에 멀쩡한 장비를 오프라인으로 기록하지 않기 위한 보수적 기본값이다.
     */
    fun isLaneConnected(packet: ByteArray, blockOffset: Int): Boolean {
        if (blockOffset < 0 || blockOffset + SpeedGateProtocolConstants.STATUS_DATA_LENGTH > packet.size) {
            return true
        }

        val errorCodeOffset = 41
        var restAllZero = true
        for (i in 1 until SpeedGateProtocolConstants.STATUS_DATA_LENGTH) {
            if (i == errorCodeOffset) continue
            if (packet[blockOffset + i] != 0.toByte()) {
                restAllZero = false
                break
            }
        }

        // 레인번호/에러코드를 제외한 본문에 값이 하나라도 있으면 살아있는 장비다.
        if (!restAllZero) return true

        val errorCode = packet[blockOffset + errorCodeOffset].toInt() and 0xFF
        // errorCode 0(=블록 전체 0) 또는 3 이상(FAIL)이면 미연결, 1/2는 연결로 본다.
        return errorCode in 1..2
    }

    /** DataInfo의 `LOCAL GATE LANE COUNT` 필드(오프셋 71, 즉 Header+DataInfo의 마지막 바이트)를 읽는다. */
    fun laneCountOf(packet: ByteArray): Int {
        if (packet.size <= LANE_COUNT_OFFSET) return 0
        return (packet[LANE_COUNT_OFFSET].toInt() and 0xFF).coerceAtMost(SpeedGateProtocolConstants.MAX_LANE_COUNT)
    }

    private fun diffLane(previous: ByteArray, current: ByteArray, offset: Int, laneNumber: Int): LaneStatusChange {
        fun changed(start: Int, length: Int) = !regionEquals(previous, current, offset + start, length)

        return LaneStatusChange(
            laneNumber = laneNumber,
            basicChanged = changed(0, 10), // 레인번호/타입/모드/보안/시간/유저카운트/총카운트
            sensorChanged = changed(10, 32),
            outputChanged = changed(42, 8),
            motorChanged = changed(50, 4),
            masterInChanged = changed(54, 4),
            // 게이트 동작상태1(58..69, 12byte) + 동작상태2(72..73, 2byte).
            // 모터 부하(70..71)는 매 패킷 미세하게 요동치는 아날로그 값이므로 레거시
            // `ClsPacketAnalyzer.CheckStatusSubSections`와 동일하게 변경 판정에서 제외한다 —
            // 포함하면 항상 "변경됨"이 되어 DB 쓰기 생략 최적화가 무력화된다.
            operationStatusChanged = changed(58, 12) || changed(72, 2),
        )
    }

    private fun regionEquals(
        previous: ByteArray,
        current: ByteArray,
        previousOffset: Int,
        length: Int,
        currentOffset: Int = previousOffset,
    ): Boolean {
        if (previousOffset < 0 || currentOffset < 0) return false
        if (previousOffset + length > previous.size || currentOffset + length > current.size) return false
        for (i in 0 until length) {
            if (previous[previousOffset + i] != current[currentOffset + i]) return false
        }
        return true
    }
}
