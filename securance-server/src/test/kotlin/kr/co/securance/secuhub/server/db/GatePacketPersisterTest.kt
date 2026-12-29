package kr.co.securance.secuhub.server.db

import kotlin.test.assertNull
import org.mockito.Mockito
import org.mockito.Mockito.doAnswer
import kr.co.securance.secuhub.server.db.GateDbWriteTask
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kr.co.securance.secuhub.domain.entity.DataReceive
import kr.co.securance.secuhub.domain.entity.DataReceiveAck
import kr.co.securance.secuhub.domain.entity.DataReceiveAnalysis
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.DataReceiveAckRepository
import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.domain.repository.DataReceiveFailRepository
import kr.co.securance.secuhub.domain.repository.DataReceiveRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.GateLaneInfo
import kr.co.securance.secuhub.protocol.GateStatusAnalyzer
import kr.co.securance.secuhub.protocol.SpeedFlapGateProtocolCodec
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.server.connection.GateConnectionActor
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.control.GateFaultResolutionService
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [GatePacketPersister.persistStatusAnalysis] 검증(2026-08-14 "당일 전체 상태 데이터 저장" 기능 +
 * dtl_type 캐시 staleness 수정). [OprStatusPersisterTest]와 동일하게 실제 [GateDbWriteQueue]
 * (shardCount=1)를 쓰고 `Mockito.timeout`으로 비동기 완료를 기다린다.
 */
/** Kotlin non-null 파라미터에 Mockito 매처를 넘기기 위한 우회. */
@Suppress("UNCHECKED_CAST")
private fun <T> anyTask(): T {
    Mockito.any<T>()
    return null as T
}

class GatePacketPersisterTest {

    private val offsets = GateStatusAnalyzer.StatusOffset

    private fun statusPacket(
        vararg laneBlocks: ByteArray,
        tail: ByteArray = ByteArray(SpeedGateProtocolConstants.TAIL_LENGTH),
    ): ByteArray {
        val header = ByteArray(SpeedGateProtocolConstants.HEADER_LENGTH)
        header[SpeedGateProtocolConstants.HeaderOffset.STX] = SpeedGateProtocolConstants.STX
        header[SpeedGateProtocolConstants.HeaderOffset.OBJECT_CODE] = SpeedGateProtocolConstants.ObjectCode.GATE_STATUS

        val info = ByteArray(SpeedGateProtocolConstants.DATA_INFO_LENGTH)
        info[SpeedGateProtocolConstants.DATA_INFO_LENGTH - 1] = laneBlocks.size.toByte()

        val body = header + info + laneBlocks.reduce { acc, bytes -> acc + bytes }
        return body + tail
    }

    private fun laneBlock(laneNo: Int, errCheck: Int = GateStatusAnalyzer.ErrorCheck.NORMAL, totalCount: Long = 0): ByteArray =
        ByteArray(SpeedGateProtocolConstants.STATUS_DATA_LENGTH).apply {
            this[offsets.LANE_NUMBER] = laneNo.toByte()
            this[offsets.GATE_TYPE] = 1
            this[offsets.ERROR_CHECK] = errCheck.toByte()
            this[offsets.TOTAL_COUNT] = ((totalCount shr 24) and 0xFF).toByte()
            this[offsets.TOTAL_COUNT + 1] = ((totalCount shr 16) and 0xFF).toByte()
            this[offsets.TOTAL_COUNT + 2] = ((totalCount shr 8) and 0xFF).toByte()
            this[offsets.TOTAL_COUNT + 3] = (totalCount and 0xFF).toByte()
        }

    private fun newState(dtlIp: String, dtlType: Int = 1): GateConnectionState =
        GateConnectionState(
            dtlIp = dtlIp,
            gateTypeCode = 1,
            codec = SpeedFlapGateProtocolCodec(),
            connection = mock(Connection::class.java),
            outbound = mock(NettyOutbound::class.java),
            actor = GateConnectionActor(dtlIp, Dispatchers.Default, queueCapacity = 100),
            laneInfo = listOf(
                GateLaneInfo(locId = 1, grpId = 70, dtlId = 159, dtlLaneNo = 1, dtlType = dtlType, analysisYn = true, dtlName = "캐시된이름"),
            ),
        )

    private fun newPersister(
        analysisRepository: DataReceiveAnalysisRepository,
        gateDetailRepository: GateDetailRepository = mock(GateDetailRepository::class.java),
        dataReceiveRepository: DataReceiveRepository = mock(DataReceiveRepository::class.java),
        faultResolutionService: GateFaultResolutionService = mock(GateFaultResolutionService::class.java),
    ): GatePacketPersister = GatePacketPersister(
        GateDbWriteQueue(shardCount = 1),
        dataReceiveRepository,
        mock(DataReceiveAckRepository::class.java),
        mock(DataReceiveFailRepository::class.java),
        analysisRepository,
        gateDetailRepository,
        faultResolutionService,
    )

    @Test
    fun `정상 상태가 처음 수신되면 새 행을 INSERT한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals("NOR", captor.value.analTp)
        assertEquals(100L, captor.value.descTotalCount)
    }

    @Test
    fun `anal_header와 anal_tail을 원시 패킷의 Header Tail 구간으로 채운다`() {
        // 회귀 방지(2026-08-14) — DataReceiveAnalysis 엔티티에 매핑은 있었지만 실제로 채우는
        // 코드가 없어 늘 NULL로 저장되던 문제.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")
        val packet = statusPacket(laneBlock(laneNo = 1, totalCount = 100))

        persister.persistStatusAnalysis(state, packet)

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        val headerHex = kr.co.securance.secuhub.common.util.HexCodec.toHex(
            packet.copyOfRange(0, SpeedGateProtocolConstants.HEADER_LENGTH),
        )
        val tailHex = kr.co.securance.secuhub.common.util.HexCodec.toHex(
            packet.copyOfRange(packet.size - SpeedGateProtocolConstants.TAIL_LENGTH, packet.size),
        )
        assertEquals(headerHex, captor.value.analHeader)
        assertEquals(tailHex, captor.value.analTail)
    }

    @Test
    fun `rcv_id는 같은 장비의 최신 원시 수신 행 PK로 채운다`() {
        // 회귀 방지(2026-08-14) — 이전에는 항상 0으로 고정되어 tb_data_rcv와의 FK 추적이 불가능했다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val dataReceiveRepository = mock(DataReceiveRepository::class.java)
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")).thenReturn(
            DataReceive(rcvId = 4242L, rcvDate = "202608141200", dtlIp = "192.168.0.205", dtlLaneNo = 1),
        )
        val persister = newPersister(analysisRepository, dataReceiveRepository = dataReceiveRepository)
        val state = newState("192.168.0.205")

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals(4242L, captor.value.rcvId)
    }

    /**
     * 코드 리뷰 지적 D-1(2026-08-20) 회귀 테스트 — [GatePacketPersister.resolveRcvId]("가장 최신
     * 행"으로 추정)가 아니라 [GatePacketPersister.persistReceivedPacket]이 돌려주는 `Deferred`가
     * 실제로 사용되는지 확인한다.
     *
     * 시나리오: `findTopByDtlIpOrderByRcvIdDesc`(폴백 경로)는 **이전 패킷**의 행(rcv_id=1111,
     * 다른 dtl_lane_no)을 돌려주도록 일부러 잘못 스텁하고, 이번 패킷의 실제 원시 INSERT는
     * rcv_id=7777로 저장되게 한다. `persistReceivedPacket`의 반환값을 `persistStatusAnalysis`에
     * 넘기면 폴백을 거치지 않고 7777이 곧바로 쓰여야 한다 — 큐 드롭/재시도 경합으로 폴백이 엉뚱한
     * 과거 행을 가리키던 문제가 실제 API 조합에서 재현되지 않음을 증명한다.
     */
    @Test
    fun `persistReceivedPacket의 Deferred를 넘기면 폴백(최신 행 추정) 대신 이번 패킷의 실제 rcv_id를 쓴다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)

        val dataReceiveRepository = mock(DataReceiveRepository::class.java)
        // 폴백 경로가 쓰였다면 이 값(1111, 이전 패킷)이 뒤섞였을 것이다 — 실제로는 안 쓰여야 한다.
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")).thenReturn(
            DataReceive(rcvId = 1111L, rcvDate = "202608141159", dtlIp = "192.168.0.205", dtlLaneNo = 1),
        )
        // 이번 패킷의 실제 INSERT는 IDENTITY 생성 PK 7777로 저장된다(Hibernate의 save() 동작 흉내).
        `when`(dataReceiveRepository.save(org.mockito.ArgumentMatchers.any(DataReceive::class.java))).thenAnswer { invocation ->
            val arg = invocation.arguments[0] as DataReceive
            DataReceive(rcvId = 7777L, rcvDate = arg.rcvDate, dtlIp = arg.dtlIp, dtlLaneNo = arg.dtlLaneNo)
        }

        val persister = newPersister(analysisRepository, dataReceiveRepository = dataReceiveRepository)
        val state = newState("192.168.0.205")
        val packet = statusPacket(laneBlock(laneNo = 1, totalCount = 100))

        val gatePacket = kr.co.securance.secuhub.protocol.GatePacket(
            command1 = SpeedGateProtocolConstants.Command1.SEND_DATA,
            command2 = SpeedGateProtocolConstants.Command2.READ,
            objectCode = SpeedGateProtocolConstants.ObjectCode.GATE_STATUS,
            dataInfoLength = SpeedGateProtocolConstants.DATA_INFO_LENGTH,
            dataCount = 1,
            dataLength = SpeedGateProtocolConstants.STATUS_DATA_LENGTH,
            raw = packet,
        )
        val rcvIdDeferred = persister.persistReceivedPacket(state, gatePacket, laneNo = 1)
        persister.persistStatusAnalysis(state, packet, rcvIdDeferred)

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals(7777L, captor.value.rcvId)
    }

    @Test
    fun `다중 레인 패킷의 모든 레인 분석 행이 같은 원시 행 rcv_id를 공유한다`() {
        // 회귀 방지(2026-08-14 재검토) — 원래 레인 번호로 필터링해 조회했을 때, tb_data_rcv에는
        // 대표 레인 1개로만 태그된 행이 있는 반면 이 패킷은 레인 2개로 분석되어, 대표 레인이 아닌
        // 레인(레인 2)의 분석 행은 방금 저장된 원시 행을 찾지 못하고 무관한 값(또는 0)이 채워졌다.
        // 지금은 레인 필터 없이 dtlIp만으로 조회하므로 두 레인 모두 같은 rcv_id를 가져야 한다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val dataReceiveRepository = mock(DataReceiveRepository::class.java)
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")).thenReturn(
            DataReceive(rcvId = 9999L, rcvDate = "202608141200", dtlIp = "192.168.0.205", dtlLaneNo = 1),
        )
        val gateDetailRepository = mock(GateDetailRepository::class.java)
        val persister = newPersister(analysisRepository, gateDetailRepository, dataReceiveRepository)
        val state = GateConnectionState(
            dtlIp = "192.168.0.205",
            gateTypeCode = 1,
            codec = SpeedFlapGateProtocolCodec(),
            connection = mock(Connection::class.java),
            outbound = mock(NettyOutbound::class.java),
            actor = GateConnectionActor("192.168.0.205", Dispatchers.Default, queueCapacity = 100),
            laneInfo = listOf(
                GateLaneInfo(locId = 1, grpId = 70, dtlId = 159, dtlLaneNo = 1, dtlType = 1, analysisYn = true, dtlName = "1번레인"),
                GateLaneInfo(locId = 1, grpId = 70, dtlId = 160, dtlLaneNo = 2, dtlType = 1, analysisYn = true, dtlName = "2번레인"),
            ),
        )

        persister.persistStatusAnalysis(
            state,
            statusPacket(laneBlock(laneNo = 1, totalCount = 100), laneBlock(laneNo = 2, totalCount = 200)),
        )

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(2)).save(captor.capture())
        assertTrue(captor.allValues.all { it.rcvId == 9999L })
    }

    @Test
    fun `다중 레인 패킷에서 rcv_id 조회는 레인 수와 무관하게 패킷당 한 번만 실행된다`() {
        // 회귀 방지(2026-08-20 Opus 전체 리뷰 지적) — 이전에는 레인마다 독립적으로
        // resolveRcvId(findTopByDtlIpOrderByRcvIdDesc)를 재조회해, 최고빈도 경로(상태 upsert)에서
        // 레인 수만큼 동일한 SELECT가 반복됐다. GateDbWriteQueue가 같은 dtlIp의 태스크를 같은 샤드
        // 워커에서 순차 실행함을 이용해 패킷당 1회로 공유하도록 고쳤다 — 이 테스트는 3레인 패킷에서
        // 실제로 조회가 1회만 일어나는지 확인한다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val dataReceiveRepository = mock(DataReceiveRepository::class.java)
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")).thenReturn(
            DataReceive(rcvId = 7777L, rcvDate = "202608141200", dtlIp = "192.168.0.205", dtlLaneNo = 1),
        )
        val gateDetailRepository = mock(GateDetailRepository::class.java)
        val persister = newPersister(analysisRepository, gateDetailRepository, dataReceiveRepository)
        val state = GateConnectionState(
            dtlIp = "192.168.0.205",
            gateTypeCode = 1,
            codec = SpeedFlapGateProtocolCodec(),
            connection = mock(Connection::class.java),
            outbound = mock(NettyOutbound::class.java),
            actor = GateConnectionActor("192.168.0.205", Dispatchers.Default, queueCapacity = 100),
            laneInfo = listOf(
                GateLaneInfo(locId = 1, grpId = 70, dtlId = 159, dtlLaneNo = 1, dtlType = 1, analysisYn = true, dtlName = "1번레인"),
                GateLaneInfo(locId = 1, grpId = 70, dtlId = 160, dtlLaneNo = 2, dtlType = 1, analysisYn = true, dtlName = "2번레인"),
                GateLaneInfo(locId = 1, grpId = 70, dtlId = 161, dtlLaneNo = 3, dtlType = 1, analysisYn = true, dtlName = "3번레인"),
            ),
        )

        persister.persistStatusAnalysis(
            state,
            statusPacket(laneBlock(laneNo = 1, totalCount = 100), laneBlock(laneNo = 2, totalCount = 200), laneBlock(laneNo = 3, totalCount = 300)),
        )

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(3)).save(captor.capture())
        verify(dataReceiveRepository, times(1)).findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")
    }

    @Test
    fun `anal_data_object_code는 패킷 헤더에서 채운다`() {
        // 2026-08-26 축소 — GateControl이 write-only로 판단해 dev DB에서 실제로 DROP한 30개
        // `anal_data_*` 컬럼(이 테스트가 원래 검증하던 analDataStx/analDataGateName/analDataIp/
        // analDataAddress 포함)을 엔티티/GateStatusAnalysisPersister 매핑에서도 제거했다 —
        // 살아남은 3개 중 헤더 파생 필드는 analDataObjectCode뿐이다. V33 마이그레이션 및
        // DataReceiveAnalysis KDoc 참고.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        val saved = captor.value
        assertEquals("4D", saved.analDataObjectCode) // ObjectCode.GATE_STATUS
    }

    @Test
    fun `같은 장비의 원시 수신 행을 찾지 못하면 rcv_id는 0으로 폴백한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val dataReceiveRepository = mock(DataReceiveRepository::class.java)
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc(anyString())).thenReturn(null)
        val persister = newPersister(analysisRepository, dataReceiveRepository = dataReceiveRepository)
        val state = newState("192.168.0.205")

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals(0L, captor.value.rcvId)
    }

    @Test
    fun `직전과 분석 결과가 완전히 동일하면 새 행 대신 rcv_date만 갱신한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")
        val packet = statusPacket(laneBlock(laneNo = 1, totalCount = 100))

        // 1차 수신 — 새 행 INSERT.
        persister.persistStatusAnalysis(state, packet)
        val firstCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(firstCaptor.capture())
        val firstSaved = firstCaptor.value
        val originalAnalDate = firstSaved.analDate

        // 2차 수신 — 방금 저장된 행이 "오늘 날짜 + 동일 데이터"로 조회되도록 스텁.
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(firstSaved)
        persister.persistStatusAnalysis(state, packet)

        val allCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(2)).save(allCaptor.capture())
        // 두 번째 저장은 새 인스턴스가 아니라 기존 행(firstSaved) 그대로 재사용해야 한다(= 새 행 없음).
        assertSame(firstSaved, allCaptor.allValues[1])
        // Codex 리뷰(2026-08-14) P2 지적 회귀 방지 — 동일 데이터 반복 시 anal_date는 최초 기록
        // 시각을 그대로 유지해야 한다(요구사항: "수신일자만 갱신").
        assertEquals(originalAnalDate, allCaptor.allValues[1].analDate)
    }

    @Test
    fun `동일 데이터 반복 시 rcv_date와 함께 rcv_id anal_header anal_tail도 최신 원본 패킷 값으로 갱신한다`() {
        // 회귀 방지 테스트(Codex 적대적 리뷰 지적, 2026-08-14) — 이전에는 rcv_date만 최신 시각으로
        // 바꾸고 rcv_id/rcv_raw/anal_header/anal_tail은 최초 INSERT 시점(과거 tb_data_rcv 행/원본
        // 바이트)에 그대로 머물러 있어, rcv_date가 가리키는 시각과 실제로 참조하는 원본 패킷이
        // 서로 다른 수신 이벤트를 가리키는 모순이 생겼다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val dataReceiveRepository = mock(DataReceiveRepository::class.java)
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")).thenReturn(
            DataReceive(rcvId = 1111L, rcvDate = "202608141200", dtlIp = "192.168.0.205", dtlLaneNo = 1),
        )
        val persister = newPersister(analysisRepository, dataReceiveRepository = dataReceiveRepository)
        val state = newState("192.168.0.205")
        val packet = statusPacket(laneBlock(laneNo = 1, totalCount = 100))

        // 1차 수신 — 새 행 INSERT, rcv_id=1111.
        persister.persistStatusAnalysis(state, packet)
        val firstCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(firstCaptor.capture())
        val firstSaved = firstCaptor.value
        assertEquals(1111L, firstSaved.rcvId)

        // 2차 수신 — 동일 데이터지만 새 원시 행(rcv_id=2222)이 함께 적재됐다고 가정한다.
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(firstSaved)
        `when`(dataReceiveRepository.findTopByDtlIpOrderByRcvIdDesc("192.168.0.205")).thenReturn(
            DataReceive(rcvId = 2222L, rcvDate = "202608141201", dtlIp = "192.168.0.205", dtlLaneNo = 1),
        )
        persister.persistStatusAnalysis(state, packet)

        val allCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(2)).save(allCaptor.capture())
        val updated = allCaptor.allValues[1]
        assertSame(firstSaved, updated)
        // rcv_id가 최신 원시 행(2222)을 가리켜야 한다 — rcv_date와 rcv_id가 같은 패킷을 나타낸다.
        assertEquals(2222L, updated.rcvId)
        assertEquals(firstSaved.analHeader, updated.analHeader)
        assertEquals(firstSaved.analTail, updated.analTail)
    }

    @Test
    fun `연결 캐시와 실 DB 식별정보가 달라도 동일 데이터가 반복되면 rcv_date만 갱신한다`() {
        // Codex 리뷰(2026-08-14) P1 지적 회귀 방지 — dtl_type 등 식별정보가 tb_gate_dtl 재조회로
        // 최신화된 뒤에도(=저장된 행의 식별정보와 커넥션 캐시가 어긋난 뒤에도), 동일 데이터가
        // 반복되면 식별정보 불일치 때문에 매번 새 행이 INSERT되면 안 된다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val gateDetailRepository = mock(GateDetailRepository::class.java)
        val location = GateLocation(locId = 77, locName = "새위치")
        val group = GateGroup(grpId = 88, location = location, grpName = "새그룹")
        val liveDetail = GateDetail(
            dtlId = 159, location = location, group = group,
            dtlIp = "192.168.0.205", dtlLaneNo = 1, dtlType = 9, dtlName = "새이름",
        )
        `when`(gateDetailRepository.findByDtlIpAndDtlLaneNo("192.168.0.205", 1)).thenReturn(liveDetail)
        val persister = newPersister(analysisRepository, gateDetailRepository)
        val state = newState("192.168.0.205", dtlType = 1) // 캐시는 여전히 dtlType=1(라이브 값 9와 불일치)
        val packet = statusPacket(laneBlock(laneNo = 1, totalCount = 100))

        // 1차 수신 — 새 행 INSERT(라이브 조회로 dtlType=9 반영).
        persister.persistStatusAnalysis(state, packet)
        val firstCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(firstCaptor.capture())
        val firstSaved = firstCaptor.value
        assertEquals(9, firstSaved.dtlType)

        // 2차 수신 — 동일 데이터. 저장된 행(dtlType=9)과 커넥션 캐시(dtlType=1)가 어긋나 있어도
        // 새 행이 아니라 기존 행 재사용(rcv_date만 갱신)이어야 한다.
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(firstSaved)
        persister.persistStatusAnalysis(state, packet)

        val allCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(2)).save(allCaptor.capture())
        assertSame(firstSaved, allCaptor.allValues[1])
    }

    @Test
    fun `상태가 하루 종일 동일해도 날짜가 바뀌면 최신 식별정보로 다시 INSERT한다`() {
        // Codex 적대적 리뷰(2026-08-14) 지적 대응 — isSameContent가 식별정보를 비교하지 않게 되면서
        // (P1 수정) "상태가 전혀 안 바뀌면 식별정보가 무기한 정체되는 것 아니냐"는 지적을 받았다.
        // 실제로는 anal_date를 절대 갱신하지 않으므로(P2 수정) 자정을 넘기면 "오늘 날짜" 조건이
        // 깨져 무조건 한 번은 새 INSERT(+resolveLaneIdentity)가 일어난다 — 이 경계(worst-case
        // staleness ≤ 하루)를 여기서 고정한다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val gateDetailRepository = mock(GateDetailRepository::class.java)
        val location = GateLocation(locId = 77, locName = "새위치")
        val group = GateGroup(grpId = 88, location = location, grpName = "새그룹")
        val liveDetail = GateDetail(
            dtlId = 159, location = location, group = group,
            dtlIp = "192.168.0.205", dtlLaneNo = 1, dtlType = 9, dtlName = "새이름",
        )
        `when`(gateDetailRepository.findByDtlIpAndDtlLaneNo("192.168.0.205", 1)).thenReturn(liveDetail)
        val persister = newPersister(analysisRepository, gateDetailRepository)
        val state = newState("192.168.0.205", dtlType = 1)
        val packet = statusPacket(laneBlock(laneNo = 1, totalCount = 100))

        // 1차 수신 — 새 행 INSERT.
        persister.persistStatusAnalysis(state, packet)
        val firstCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(firstCaptor.capture())
        val firstSaved = firstCaptor.value

        // "어제" 저장된 행처럼 보이도록 anal_date를 하루 전으로 되돌린다(내용은 그대로 동일).
        firstSaved.analDate = "20260101" + firstSaved.analDate.substring(8)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(firstSaved)

        // 2차 수신 — 내용은 완전히 동일하지만 최신 행이 "오늘"이 아니므로 새로 INSERT되어야 한다.
        persister.persistStatusAnalysis(state, packet)

        val allCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(2)).save(allCaptor.capture())
        assertNotSame(firstSaved, allCaptor.allValues[1])
        assertEquals(9, allCaptor.allValues[1].dtlType)
    }

    @Test
    fun `데이터가 바뀌면 동일한 날짜라도 새 행을 INSERT한다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))
        val firstCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(firstCaptor.capture())
        val firstSaved = firstCaptor.value

        // 통행량(total_count)이 바뀐 상태로 재수신 — "동일 데이터"가 아니므로 새 행이어야 한다.
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(firstSaved)
        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 101)))

        val allCaptor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000).times(2)).save(allCaptor.capture())
        assertNotSame(firstSaved, allCaptor.allValues[1])
        assertEquals(101L, allCaptor.allValues[1].descTotalCount)
    }

    @Test
    fun `같은 날 같은 내용의 미해결 장애가 있으면 새 행을 만들지 않고 내용이 다르면 새로 남긴다`() {
        val saves = java.util.concurrent.CopyOnWriteArrayList<DataReceiveAnalysis>()
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java) { invocation ->
            when {
                invocation.method.name == "save" -> invocation.getArgument<DataReceiveAnalysis>(0).also { saves += it }
                invocation.method.name.startsWith("findTop20") -> saves.distinct().reversed()
                else -> null
            }
        }
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")
        fun fault(totalCount: Long, operation: Int = 0) = statusPacket(
            laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR, totalCount = totalCount)
                .also { it[offsets.OPERATION_SENSOR1] = operation.toByte() },
        )
        fun awaitSaves(count: Int) {
            val deadline = System.currentTimeMillis() + 5_000
            while (saves.size < count && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(count, saves.size)
        }

        persister.persistStatusAnalysis(state, fault(100))
        persister.persistStatusAnalysis(state, fault(101))
        awaitSaves(2)
        assertSame(saves[0], saves[1], "통과 인원만 바뀐 같은 장애는 기존 행을 갱신한다")

        persister.persistStatusAnalysis(state, fault(102, operation = 3))
        awaitSaves(3)
        assertNotSame(saves[0], saves[2])
    }

    @Test
    fun `장애 중 개폐만 바뀌면 같은 장애로 보고 새 행을 만들지 않는다`() {
        val saves = java.util.concurrent.CopyOnWriteArrayList<DataReceiveAnalysis>()
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java) { invocation ->
            when {
                invocation.method.name == "save" -> invocation.getArgument<DataReceiveAnalysis>(0).also { saves += it }
                invocation.method.name.startsWith("findTop20") -> saves.distinct().reversed()
                else -> null
            }
        }
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.207")

        // 모터 장애와, 채널을 알 수 없는 장애(ERROR CHECK만 3) 둘 다 확인한다.
        for (motor in listOf(3, 0)) {
            saves.clear()
            for ((index, open) in listOf(0, 1, 0).withIndex()) {
                persister.persistStatusAnalysis(
                    state,
                    statusPacket(
                        laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR).also {
                            it[offsets.MAIN_MOTOR_ERROR] = motor.toByte()
                            it[offsets.OPEN_CLOSE] = open.toByte()
                        },
                    ),
                )
                val deadline = System.currentTimeMillis() + 5_000
                while (saves.size < index + 1 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            }
            assertEquals(3, saves.size)
            assertEquals(1, saves.distinct().size, "모터 값 $motor")
        }
    }

    @Test
    fun `다른 장애가 남아 있어도 화재와 비상이 꺼진 것을 따로 표시한다`() {
        // 표시하지 않으면 같은 날 화재가 다시 났을 때 기존 미해결 행의 시각만 갱신돼 팝업이 뜨지 않는다.
        val marks = java.util.concurrent.CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
        val resolution = mock(GateFaultResolutionService::class.java) { invocation ->
            if (invocation.method.name == "markFireEmergencyOff") marks += invocation.getArgument<Boolean>(2) to invocation.getArgument<Boolean>(3)
            0
        }
        val persister = GatePacketPersister(
            GateDbWriteQueue(shardCount = 1),
            mock(DataReceiveRepository::class.java),
            mock(DataReceiveAckRepository::class.java),
            mock(DataReceiveFailRepository::class.java),
            mock(DataReceiveAnalysisRepository::class.java),
            mock(GateDetailRepository::class.java),
            resolution,
        )
        val state = newState("192.168.0.205")
        fun fault(fire: Int, emergency: Int) = statusPacket(
            laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR).also {
                it[offsets.FIRE_ALARM] = fire.toByte()
                it[69] = emergency.toByte()
            },
        )

        persister.persistStatusAnalysis(state, fault(fire = 1, emergency = 1))
        Thread.sleep(300)
        assertEquals(emptyList<Any>(), marks.toList())

        persister.persistStatusAnalysis(state, fault(fire = 0, emergency = 1))
        persister.persistStatusAnalysis(state, fault(fire = 0, emergency = 0))
        Thread.sleep(300)
        assertEquals(listOf(true to false, true to true), marks.toList())
    }

    @Test
    fun `비상만 꺼졌다 10분 안에 다시 켜지면 같은 행을 다시 연다`() {
        val saves = java.util.concurrent.CopyOnWriteArrayList<DataReceiveAnalysis>()
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java) { invocation ->
            when {
                invocation.method.name == "save" -> invocation.getArgument<DataReceiveAnalysis>(0).also { saves += it }
                invocation.method.name.startsWith("findTop20") -> saves.distinct().reversed()
                invocation.method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.206")
        val emergency = statusPacket(
            laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR).also { it[offsets.EMERGENCY] = 1 },
        )

        persister.persistStatusAnalysis(state, emergency)
        Thread.sleep(300)
        saves.single().resolveDate = java.time.LocalDateTime.now().minusMinutes(1)
        persister.persistStatusAnalysis(state, emergency)
        Thread.sleep(300)
        assertEquals(listOf<java.time.LocalDateTime?>(null), saves.distinct().map { it.resolveDate })

        saves.first().resolveDate = java.time.LocalDateTime.now().minusMinutes(11)
        persister.persistStatusAnalysis(state, emergency)
        Thread.sleep(300)
        assertEquals(2, saves.distinct().size)
    }

    @Test
    fun `공용 DB에서 다른 클라이언트가 확인한 비상은 다시 켜지면 새 행으로 남긴다`() {
        val saves = java.util.concurrent.CopyOnWriteArrayList<DataReceiveAnalysis>()
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java) { invocation ->
            when {
                invocation.method.name == "save" -> invocation.getArgument<DataReceiveAnalysis>(0).also { saves += it }
                invocation.method.name.startsWith("findTop20") -> saves.distinct().reversed()
                invocation.method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        val service = mock(GateFaultResolutionService::class.java) { invocation ->
            when {
                invocation.method.name == "isConfirmedInSharedDb" -> true
                invocation.method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        val persister = newPersister(analysisRepository, faultResolutionService = service)
        val state = newState("192.168.0.207")
        val emergency = statusPacket(
            laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR).also { it[offsets.EMERGENCY] = 1 },
        )

        persister.persistStatusAnalysis(state, emergency)
        Thread.sleep(300)
        saves.single().resolveDate = java.time.LocalDateTime.now().minusMinutes(1)
        persister.persistStatusAnalysis(state, emergency)
        Thread.sleep(300)

        assertEquals(2, saves.distinct().size)
    }

    @Test
    fun `꺼졌다가 다시 켜진 화재는 새 행으로 남긴다`() {
        val saves = java.util.concurrent.CopyOnWriteArrayList<DataReceiveAnalysis>()
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java) { invocation ->
            when {
                invocation.method.name == "save" -> invocation.getArgument<DataReceiveAnalysis>(0).also { saves += it }
                invocation.method.name.startsWith("findTop20") -> saves.distinct().reversed()
                invocation.method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        }
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")
        val fire = statusPacket(
            laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR).also { it[offsets.FIRE_ALARM] = 1 },
        )

        persister.persistStatusAnalysis(state, fire)
        Thread.sleep(300)
        saves.single().resolveDate = java.time.LocalDateTime.now() // 신호가 꺼진 시각
        persister.persistStatusAnalysis(state, fire)
        Thread.sleep(300)

        assertEquals(2, saves.distinct().size)
    }

    @Test
    fun `같은 데이터의 갱신은 원시 행과 분석 행을 새로 만들지 않고 고친다`() {
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        val dataReceiveRepository = mock(DataReceiveRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "updateStatus" -> if (invocation.getArgument<Long>(0) == 77L) 1 else 0
                "save" -> DataReceive(rcvId = 90L, rcvDate = "", dtlIp = "", dtlLaneNo = 1)
                else -> null
            }
        }
        val persister = newPersister(analysisRepository, dataReceiveRepository = dataReceiveRepository)
        val state = newState("192.168.0.205")
        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))
        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        val first = captor.value
        val stored = first.apply {
            // 저장된 행처럼 PK와 최초 기록 시각을 채운다.
            DataReceiveAnalysis::class.java.getDeclaredField("analId").also { it.isAccessible = true }.set(this, 5L)
            analDate = analDate.substring(0, 8) + "0001"
        }
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(stored)

        state.lastStatusRcvId = kotlinx.coroutines.CompletableDeferred(77L)
        val rcvId = persister.persistStatusUpdate(state, statusPacket(laneBlock(laneNo = 1, totalCount = 130)), 1)

        verify(analysisRepository, timeout(5_000).times(2)).save(captor.capture())
        assertEquals(77L, kotlinx.coroutines.runBlocking { rcvId.await() })
        assertEquals(5L, captor.value.analId)
        assertEquals(130L, captor.value.descTotalCount)
        assertEquals(stored.analDate, captor.value.analDate, "최초 기록 시각은 유지한다")
        assertEquals(77L, captor.value.rcvId)

        // 갱신할 행이 사라졌으면 새로 저장한다.
        state.lastStatusRcvId = kotlinx.coroutines.CompletableDeferred(78L)
        val inserted = persister.persistStatusUpdate(state, statusPacket(laneBlock(laneNo = 1, totalCount = 131)), 1)
        assertEquals(90L, kotlinx.coroutines.runBlocking { inserted.await() })
    }

    @Test
    fun `센서 장애는 정상 패킷이 연속 3회 들어와야 해제한다`() {
        val resolutions = java.util.concurrent.CopyOnWriteArrayList<kr.co.securance.secuhub.server.control.GateFaultCategory>()
        val resolution = mock(GateFaultResolutionService::class.java) { invocation ->
            if (invocation.method.name == "resolveByRecovery") resolutions += invocation.getArgument<kr.co.securance.secuhub.server.control.GateFaultCategory>(2)
            0
        }
        val queue = GateDbWriteQueue(shardCount = 1)
        val persister = GatePacketPersister(
            queue,
            mock(DataReceiveRepository::class.java),
            mock(DataReceiveAckRepository::class.java),
            mock(DataReceiveFailRepository::class.java),
            mock(DataReceiveAnalysisRepository::class.java),
            mock(GateDetailRepository::class.java),
            resolution,
        )
        val state = newState("192.168.0.205")
        val normal = statusPacket(laneBlock(laneNo = 1))
        val sensor = kr.co.securance.secuhub.server.control.GateFaultCategory.SENSOR
        fun drain() = Thread.sleep(300)

        persister.persistStatusAnalysis(state, normal)
        persister.observeUnchangedStatus(state, normal)
        drain()
        assertEquals(0, resolutions.count { it == sensor })

        persister.observeUnchangedStatus(state, normal)
        drain()
        assertEquals(1, resolutions.count { it == sensor })
        // 정상 상태가 이어서 들어오면 전원도 들어와 있다.
        assertEquals(1, resolutions.count { it == kr.co.securance.secuhub.server.control.GateFaultCategory.POWER })

        persister.observeUnchangedStatus(state, normal)
        drain()
        assertEquals(1, resolutions.count { it == sensor })
    }

    @Test
    fun `센서가 분리된 0 블록이 오면 정상 연속 횟수를 끊는다`() {
        val resolutions = java.util.concurrent.CopyOnWriteArrayList<kr.co.securance.secuhub.server.control.GateFaultCategory>()
        val resolution = mock(GateFaultResolutionService::class.java) { invocation ->
            if (invocation.method.name == "resolveByRecovery") resolutions += invocation.getArgument<kr.co.securance.secuhub.server.control.GateFaultCategory>(2)
            0
        }
        val persister = GatePacketPersister(
            GateDbWriteQueue(shardCount = 1),
            mock(DataReceiveRepository::class.java),
            mock(DataReceiveAckRepository::class.java),
            mock(DataReceiveFailRepository::class.java),
            mock(DataReceiveAnalysisRepository::class.java),
            mock(GateDetailRepository::class.java),
            resolution,
        )
        val state = newState("192.168.0.205")
        val disconnected = statusPacket(
            ByteArray(SpeedGateProtocolConstants.STATUS_DATA_LENGTH).also { it[offsets.LANE_NUMBER] = 1 },
        )

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1)))
        persister.persistStatusAnalysis(state, disconnected)
        repeat(3) { persister.observeUnchangedStatus(state, disconnected) }
        Thread.sleep(500)

        assertEquals(0, resolutions.count { it == kr.co.securance.secuhub.server.control.GateFaultCategory.SENSOR })
    }

    @Test
    fun `장애 해제 저장이 최종 실패하면 같은 상태 패킷을 다시 처리할 수 있게 한다`() {
        val resolution = mock(GateFaultResolutionService::class.java) { invocation ->
            if (invocation.method.name in setOf("resolveByRecovery", "markFireEmergencyOff")) throw IllegalStateException("DB 장애")
            0
        }
        val persister = GatePacketPersister(
            GateDbWriteQueue(shardCount = 1),
            mock(DataReceiveRepository::class.java),
            mock(DataReceiveAckRepository::class.java),
            mock(DataReceiveFailRepository::class.java),
            mock(DataReceiveAnalysisRepository::class.java),
            mock(GateDetailRepository::class.java),
            resolution,
        )
        val state = newState("192.168.0.205")
        val packet = statusPacket(
            laneBlock(laneNo = 1, errCheck = GateStatusAnalyzer.ErrorCheck.ERROR),
        )
        state.lastStatusPacket = packet

        persister.persistStatusAnalysis(state, packet)
        val deadline = System.currentTimeMillis() + 10_000
        while (state.lastStatusPacket != null && System.currentTimeMillis() < deadline) Thread.sleep(100)

        assertEquals(null, state.lastStatusPacket)
    }

    @Test
    fun `새 행을 INSERT할 때는 tb_gate_dtl을 다시 조회해 dtl_type 등 최신값을 반영한다`() {
        // 코드 리뷰 지적(2026-08-14) 회귀 방지 — 커넥션 캐시(dtlType=1)가 아니라 실 DB(dtlType=9)를
        // 반영해야 한다(dtl_id=159 사례: 캐시는 접속 당시 값을 재접속 전까지 계속 들고 있었다).
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val gateDetailRepository = mock(GateDetailRepository::class.java)
        val location = GateLocation(locId = 77, locName = "새위치")
        val group = GateGroup(grpId = 88, location = location, grpName = "새그룹")
        val liveDetail = GateDetail(
            dtlId = 159, location = location, group = group,
            dtlIp = "192.168.0.205", dtlLaneNo = 1, dtlType = 9, dtlName = "새이름",
        )
        `when`(gateDetailRepository.findByDtlIpAndDtlLaneNo("192.168.0.205", 1)).thenReturn(liveDetail)
        val persister = newPersister(analysisRepository, gateDetailRepository)
        val state = newState("192.168.0.205", dtlType = 1) // 캐시는 여전히 dtlType=1

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals(9, captor.value.dtlType)
        assertEquals("새이름", captor.value.descGateName)
        assertEquals(77L, captor.value.locId)
        assertEquals(88L, captor.value.grpId)
    }

    @Test
    fun `dtl_type_cd는 dtl_type을 문자열로 변환한 값으로 채운다`() {
        // 재검증(2026-08-18) — V30에서 뒤늦게 추가한 dtl_type_cd가 실제로 채워지는지 고정한다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205", dtlType = 2)

        persister.persistStatusAnalysis(state, statusPacket(laneBlock(laneNo = 1, totalCount = 100)))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals(2, captor.value.dtlType)
        assertEquals("2", captor.value.dtlTypeCd)
    }

    @Test
    fun `user_mode_cd security_mode_cd는 원본 코드값을 문자열로 채운다`() {
        // dtl_type_cd와 같은 경위(2026-08-26) — 실 DB(192.168.0.26:28031/securance_gate) 조회로
        // 엔티티 매핑이 아예 없어 두 컬럼이 항상 NULL로 저장되던 것을 확인했다. desc_user_mode/
        // desc_security_mode(표시 문자열)와 별개로 원본 코드값도 채워야 한다.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")

        val block = laneBlock(laneNo = 1, totalCount = 100).apply {
            this[offsets.USER_MODE] = 0x02
            this[offsets.SECURITY_MODE] = 0x01
        }
        persister.persistStatusAnalysis(state, statusPacket(block))

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        assertEquals("2", captor.value.userModeCd)
        assertEquals("1", captor.value.securityModeCd)
    }

    @Test
    fun `anal_data_motor_operation_count anal_data_master_in_total_count을 레인 상태 블록에서 채운다`() {
        // 2026-08-26 축소 — V30에서 매핑했던 19개 컬럼 중 GateControl이 write-only로 판단해
        // dev DB에서 실제로 DROP한 17개(analDataGateLaneNumber/analDataGateLaneCount/
        // analDataCheckSum 등 이 테스트가 원래 검증하던 필드 포함)를 엔티티/
        // GateStatusAnalysisPersister 매핑에서도 제거했다 — 살아남은 3개 중 레인 상태 블록
        // 파생 필드는 이 두 개뿐이다. V33 마이그레이션 및 DataReceiveAnalysis KDoc 참고.
        val analysisRepository = mock(DataReceiveAnalysisRepository::class.java)
        `when`(analysisRepository.findTopByDtlIpAndDtlLaneNoOrderByAnalIdDesc(anyString(), anyInt())).thenReturn(null)
        val persister = newPersister(analysisRepository)
        val state = newState("192.168.0.205")

        val block = laneBlock(laneNo = 1, totalCount = 100).apply {
            this[offsets.USER_MODE] = 0x02
            this[offsets.SECURITY_MODE] = 0x01
            this[offsets.INOUT_TIME] = 0x05
            this[offsets.USER_COUNT] = 0x03
        }
        val tail = byteArrayOf(0x12, 0x34, 0x56.toByte(), 0x78)
        val packet = statusPacket(block, tail = tail)

        persister.persistStatusAnalysis(state, packet)

        val captor = ArgumentCaptor.forClass(DataReceiveAnalysis::class.java)
        verify(analysisRepository, timeout(5_000)).save(captor.capture())
        val saved = captor.value
        assertTrue(saved.analDataMotorOperationCount.isNotEmpty())
        assertTrue(saved.analDataMasterInTotalCount.isNotEmpty())
    }

    @Test
    fun `persistAck는 ack_header ack_data ack_tail을 Header Data Tail 구간으로 분할해 채운다`() {
        // 재검증(2026-08-18) — ack_raw만 채워지고 ack_header/ack_data/ack_tail은 늘 NULL이던 문제.
        val ackRepository = mock(DataReceiveAckRepository::class.java)
        val persister = GatePacketPersister(
            GateDbWriteQueue(shardCount = 1),
            mock(DataReceiveRepository::class.java),
            ackRepository,
            mock(DataReceiveFailRepository::class.java),
            mock(DataReceiveAnalysisRepository::class.java),
            mock(GateDetailRepository::class.java),
            mock(GateFaultResolutionService::class.java),
        )
        val state = newState("192.168.0.205")
        // Header(27) + Data(3) + Tail(4) = 34바이트, 각 구간을 구분할 수 있도록 순번을 채운다.
        val raw = ByteArray(SpeedGateProtocolConstants.HEADER_LENGTH + 3 + SpeedGateProtocolConstants.TAIL_LENGTH) {
            it.toByte()
        }

        persister.persistAck(state, raw, laneNo = 1)

        val captor = ArgumentCaptor.forClass(DataReceiveAck::class.java)
        verify(ackRepository, timeout(5_000)).save(captor.capture())
        val saved = captor.value
        val headerHex = kr.co.securance.secuhub.common.util.HexCodec.toHex(
            raw.copyOfRange(0, SpeedGateProtocolConstants.HEADER_LENGTH),
        )
        val dataHex = kr.co.securance.secuhub.common.util.HexCodec.toHex(
            raw.copyOfRange(
                SpeedGateProtocolConstants.HEADER_LENGTH,
                raw.size - SpeedGateProtocolConstants.TAIL_LENGTH,
            ),
        )
        val tailHex = kr.co.securance.secuhub.common.util.HexCodec.toHex(
            raw.copyOfRange(raw.size - SpeedGateProtocolConstants.TAIL_LENGTH, raw.size),
        )
        assertEquals(kr.co.securance.secuhub.common.util.HexCodec.toHex(raw), saved.ackRaw)
        assertEquals(headerHex, saved.ackHeader)
        assertEquals(dataHex, saved.ackData)
        assertEquals(tailHex, saved.ackTail)
    }

    @Test
    fun `상태 분석 저장이 최종 실패하면 같은 상태 패킷을 다시 저장할 수 있게 한다`() {
        // 직전 패킷이 남아 있으면 같은 화재 패킷은 "변화 없음"으로 판단돼 DB가 복구돼도 저장되지 않는다.
        val dbWriteQueue = mock(GateDbWriteQueue::class.java)
        val tasks = mutableListOf<GateDbWriteTask>()
        doAnswer { invocation -> tasks += invocation.getArgument<GateDbWriteTask>(0); null }
            .`when`(dbWriteQueue).enqueue(anyTask())
        val persister = GatePacketPersister(
            dbWriteQueue,
            mock(DataReceiveRepository::class.java),
            mock(DataReceiveAckRepository::class.java),
            mock(DataReceiveFailRepository::class.java),
            mock(DataReceiveAnalysisRepository::class.java),
            mock(GateDetailRepository::class.java),
            mock(GateFaultResolutionService::class.java),
        )
        for (errCheck in listOf(GateStatusAnalyzer.ErrorCheck.NORMAL, GateStatusAnalyzer.ErrorCheck.ERROR)) {
            tasks.clear()
            val state = newState("192.168.0.206")
            val packet = statusPacket(laneBlock(laneNo = 1, errCheck = errCheck))
            state.lastStatusPacket = packet

            persister.persistStatusAnalysis(state, packet)
            runBlocking { tasks.mapNotNull { it.onDropOrFinalFailure }.forEach { it.invoke() } }

            assertNull(state.lastStatusPacket, "errCheck=$errCheck")
        }
    }
}
