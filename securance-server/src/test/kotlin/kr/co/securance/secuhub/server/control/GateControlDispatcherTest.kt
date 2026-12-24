package kr.co.securance.secuhub.server.control

import kotlinx.coroutines.Dispatchers
import kr.co.securance.secuhub.protocol.SpeedGateProtocolConstants
import kr.co.securance.secuhub.common.util.HexCodec
import kr.co.securance.secuhub.domain.entity.DataSend
import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.GateLaneInfo
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.protocol.SpeedFlapGateProtocolCodec
import kr.co.securance.secuhub.protocol.SpeedGateControlCommand
import kr.co.securance.secuhub.protocol.SpeedGatePacketCodec
import kr.co.securance.secuhub.server.config.ServerModeConfig
import kr.co.securance.secuhub.server.connection.GateConnectionActor
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import kr.co.securance.secuhub.server.connection.GateConnectionState
import kr.co.securance.secuhub.server.db.GateDbWriteQueue
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.data.domain.Pageable
import org.springframework.orm.ObjectOptimisticLockingFailureException
import reactor.netty.Connection
import reactor.netty.NettyOutbound
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [GateControlDispatcher] 검증(2차 스프린트 1번 항목 — SendControlJob 정교화).
 *
 * 레거시 `ClsQuartzJobSendControl`은 소켓/DB/Quartz가 한 클래스에 엉켜 단위 테스트가 불가능했고,
 * 그 결과 중복 전송·명령 유실 버그가 실장비에서만 드러났다. 여기서는 시계를 주입해
 * 쿨다운/ACK 타임아웃/재시도 한도를 결정적으로 검증한다.
 */
class GateControlDispatcherTest {

    private val codec = SpeedFlapGateProtocolCodec()
    private val states = mutableListOf<GateConnectionState>()

    /** 이 PC의 주소와 겹치지 않는 문서용 주소(RFC 5737). */
    private val OTHER_SERVER = "192.0.2.92"

    /** `tb_data_snd.snd_date` 포맷 — [GateControlDispatcher]/[QueuedGateControlService]와 동일. */
    private val SEND_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    /** 테스트가 시간을 임의로 진행시킬 수 있는 시계. */
    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.systemDefault()
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now
        fun advance(duration: Duration) {
            now = now.plus(duration)
        }
    }

    /** 소켓 write를 가로채 기록하는 레지스트리 대역. */
    private class RecordingRegistry : GateConnectionRegistryImpl(
        mock(NetStateRepository::class.java),
        GateDbWriteQueue(shardCount = 1),
        mock(GateDetailRepository::class.java),
        ServerModeConfig(),
    ) {
        val sentPackets = mutableListOf<ByteArray>()
        var acceptSend = true

        override fun sendRaw(state: GateConnectionState, packet: ByteArray, beforeWrite: () -> Unit): Boolean {
            if (!acceptSend) return false
            beforeWrite()
            sentPackets += packet
            return true
        }
    }

    private fun connect(registry: RecordingRegistry, dtlIp: String): GateConnectionState {
        val state = GateConnectionState(
            dtlIp = dtlIp,
            gateTypeCode = 1,
            codec = codec,
            connection = mock(Connection::class.java),
            outbound = mock(NettyOutbound::class.java),
            actor = GateConnectionActor(dtlIp, Dispatchers.Default, queueCapacity = 100),
            laneInfo = listOf(
                GateLaneInfo(locId = 7, grpId = 3, dtlId = 42, dtlLaneNo = 1, dtlType = 1, analysisYn = true),
            ),
        )
        registry.register(state)
        states += state
        return state
    }

    @AfterTest
    fun tearDown() {
        states.forEach { it.actor.close() }
        states.clear()
    }

    /** 대기 중인 제어 명령 1건. `snd_id`는 테스트가 직접 지정한다. */
    private fun pendingCommand(
        sndId: Long = 1,
        dtlIp: String = "192.168.0.10",
        command: SpeedGateControlCommand = SpeedGateControlCommand.OPEN,
        laneNo: Int = 1,
    ): DataSend {
        val packet = SpeedGatePacketCodec.buildControlCommand(laneNo, command)
        return DataSend(
            sndId = sndId,
            sndDate = "20260810120000",
            dtlIp = dtlIp,
            dtlLaneNo = laneNo,
            sndUser = "operator1",
            sndTypeCd = command.legacyCode,
            sndRaw = HexCodec.toHex(packet),
        )
    }

    /**
     * `tb_data_snd` 대역. 실제 엔티티 인스턴스를 그대로 보관하므로, 디스패처가 변경한
     * `snd_yn`/`chk_yn`을 테스트가 같은 객체로 확인할 수 있다.
     */
    private fun repositoryOf(vararg rows: DataSend): DataSendRepository {
        val store = rows.toMutableList()
        val repository = mock(DataSendRepository::class.java)
        org.mockito.Mockito.`when`(repository.findSendableCommands(anyNonNull(), anyInt()))
            .thenAnswer { invocation ->
                // 실제 조회와 같은 규칙: ACK 대기 레인은 빼고, 레인마다 개폐·리셋을 먼저 한 건만 준다.
                val ips = invocation.getArgument<Collection<String>>(0)
                val busyLanes = store.filter { it.sndYn == DataSend.YES && it.chkYn == DataSend.NO }
                    .map { it.dtlIp to it.dtlLaneNo }.toSet()
                val order = compareBy<DataSend>({ if (isGateSettingRow(it)) 0 else 1 }, { it.sndId })
                store.filter { it.isPending && it.dtlIp in ips && (it.dtlIp to it.dtlLaneNo) !in busyLanes }
                    .sortedWith(order)
                    .distinctBy { it.dtlIp to it.dtlLaneNo }
                    .take(invocation.getArgument<Int>(1))
            }
        org.mockito.Mockito.`when`(repository.expireStaleGateSettings(anyNonNull()))
            .thenAnswer { invocation ->
                val cutoff = invocation.getArgument<String>(0)
                val targets = store.filter { row -> row.isPending && row.sndDate < cutoff && isGateSettingRow(row) }
                targets.forEach { it.chkYn = DataSend.FAILED }
                targets.size
            }
        org.mockito.Mockito.`when`(repository.findAwaitingAck(anyNonNull<Pageable>()))
            .thenAnswer { store.filter { row -> row.isAwaitingAck } }
        org.mockito.Mockito.`when`(repository.save(anyNonNull<DataSend>()))
            .thenAnswer { it.arguments[0] }
        stubClaim(repository, store)
        stubExpireStalePending(repository, store)
        return repository
    }

    /**
     * [DataSendRepository.expireStalePending]을 실제 벌크 UPDATE와 동등하게 흉내낸다 —
     * `snd_yn='N' AND chk_yn='N' AND snd_date < cutoff`인 행만 `chk_yn='X'`로 바꾼다(R-1 회귀 테스트용).
     */
    private fun stubExpireStalePending(repository: DataSendRepository, store: List<DataSend>) {
        org.mockito.Mockito.`when`(repository.expireStalePending(anyString()))
            .thenAnswer { invocation ->
                val cutoff = invocation.arguments[0] as String
                val targets = store.filter { it.sndYn == DataSend.NO && it.chkYn == DataSend.NO && it.sndDate < cutoff }
                targets.forEach { it.chkYn = DataSend.FAILED }
                targets.size
            }
    }

    /**
     * [DataSendRepository.claimForSend]/[DataSendRepository.releaseClaim]를 실제 DB의 원자적
     * UPDATE와 동등하게 흉내낸다 — `store`에 든 실제 엔티티를 직접 변형해 조건부 UPDATE의
     * "성공 시 1행 영향, 조건 불일치 시 0행"을 재현한다(P1 수정 회귀 테스트용).
     */
    private fun stubClaim(repository: DataSendRepository, store: List<DataSend>) {
        org.mockito.Mockito.`when`(
            repository.claimForSend(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                anyString(),
            ),
        ).thenAnswer { invocation ->
            val id = invocation.arguments[0] as Long
            val version = invocation.arguments[1] as Long
            val server = invocation.arguments[2] as String
            val row = store.find { it.sndId == id }
            if (row != null && row.sndYn == DataSend.NO && row.version == version) {
                row.sndYn = DataSend.YES
                row.sndServer = server
                row.version += 1
                1
            } else {
                0
            }
        }
        org.mockito.Mockito.`when`(repository.releaseClaim(org.mockito.ArgumentMatchers.anyLong()))
            .thenAnswer { invocation ->
                val id = invocation.arguments[0] as Long
                val row = store.find { it.sndId == id }
                if (row != null) {
                    row.sndYn = DataSend.NO
                    row.version += 1
                    1
                } else {
                    0
                }
            }
    }

    /**
     * Kotlin의 non-null 파라미터에 Mockito 매처를 쓰기 위한 우회.
     * `Mockito.any()`는 null을 반환하는데 Kotlin이 호출부에 null 검사를 넣어 NPE가 난다.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T> anyNonNull(): T {
        org.mockito.Mockito.any<T>()
        return null as T
    }

    private fun dispatcherOf(
        registry: RecordingRegistry,
        repository: DataSendRepository,
        clock: MutableClock,
        resolution: GateFaultResolutionService = mock(GateFaultResolutionService::class.java),
        properties: ControlProperties = ControlProperties(
            resendGuardSeconds = 5,
            ackTimeoutSeconds = 10,
            maxSendAttempts = 3,
        ),
    ) = GateControlDispatcher(registry, repository, resolution, properties, clock)

    // ── 전송 ─────────────────────────────────────────────────────────

    @Test
    fun `대기 중인 명령을 전송하고 snd_yn을 Y로 바꾼다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.sent)
        assertEquals(1, registry.sentPackets.size)
        assertEquals(DataSend.YES, row.sndYn)
        // 아직 장비 ACK를 못 받았으므로 확인 플래그는 N으로 남아야 한다.
        assertEquals(DataSend.NO, row.chkYn)
        assertTrue(row.isAwaitingAck)
    }

    @Test
    fun `장비가 접속되어 있지 않으면 대기 상태를 유지한다`() {
        // 명령을 성공 처리해 버리면 장비 재접속 후에도 영영 전송되지 않는다(레거시 명령 유실 패턴).
        val registry = RecordingRegistry()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val row = pendingCommand().apply { sndDate = LocalDateTime.now(clock).format(SEND_DATE_FORMAT) }
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        val summary = dispatcher.dispatchPending()

        assertEquals(0, summary.sent)
        assertTrue(registry.sentPackets.isEmpty())
        assertTrue(row.isPending, "미접속 장비의 명령은 대기 상태로 남아야 한다")
    }

    @Test
    fun `유효기간을 넘긴 미전송 대기 명령은 실패 확정되어 폴링 창을 더 이상 점유하지 않는다`() {
        // 코드 리뷰 R-1 회귀 테스트: 미접속 게이트로 향하는 오래된 명령이 대기열 조회의
        // LIMIT 창을 영구 점유해, 뒤에 발행된 정상 명령(더 큰 snd_id)이 조회조차 되지 않던 문제.
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.20") // 정상 명령의 대상 게이트만 접속돼 있다.
        val clock = MutableClock(Instant.parse("2026-08-10T13:00:00Z"))
        // snd_date는 dispatcher와 같은 clock/시스템 기본 시간대로 계산해, 테스트 실행 시간대와
        // 무관하게 결정적으로 만든다.
        val now = LocalDateTime.now(clock)
        val staleDate = now.minusSeconds(120).format(SEND_DATE_FORMAT) // pendingExpirySeconds(60초) 초과.
        val freshDate = now.minusSeconds(30).format(SEND_DATE_FORMAT) // 아직 유효기간 안.
        val stale = pendingCommand(sndId = 1, dtlIp = "192.168.0.10").apply { sndDate = staleDate } // 대상 미접속.
        val fresh = pendingCommand(sndId = 2, dtlIp = "192.168.0.20").apply { sndDate = freshDate }
        val properties = ControlProperties(pendingExpirySeconds = 60)
        val dispatcher = GateControlDispatcher(
            registry, repositoryOf(stale, fresh), mock(GateFaultResolutionService::class.java), properties, clock,
        )

        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.expired)
        assertEquals(DataSend.FAILED, stale.chkYn, "유효기간이 지난 대기 명령은 실패 확정되어야 한다")
        assertEquals(DataSend.NO, stale.sndYn, "전송 자체는 시도되지 않았으므로 snd_yn은 N으로 남는다")
        assertEquals(1, summary.sent, "실패 확정으로 비워진 자리와 무관하게, 최근 발행된 정상 명령은 전송돼야 한다")
    }

    @Test
    fun `미접속 게이트의 제어 명령도 안전 창을 넘기면 실패로 확정한다`() {
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val row = pendingCommand().apply { sndDate = LocalDateTime.now(clock).minusSeconds(31).format(SEND_DATE_FORMAT) }

        val summary = dispatcherOf(RecordingRegistry(), repositoryOf(row), clock).dispatchPending()

        assertEquals(1, summary.expired)
        assertEquals(DataSend.FAILED, row.chkYn)
    }

    @Test
    fun `안전 창을 넘긴 명령이 한 레인에 쌓여 있어도 새 명령을 바로 보낸다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val now = LocalDateTime.now(clock)
        val stale = (1L..40L).map { id -> pendingCommand(sndId = id).apply { sndDate = now.minusSeconds(60).format(SEND_DATE_FORMAT) } }
        val fresh = pendingCommand(sndId = 41).apply { sndDate = now.format(SEND_DATE_FORMAT) }

        dispatcherOf(registry, repositoryOf(*stale.toTypedArray(), fresh), clock).dispatchPending()

        assertEquals(DataSend.YES, fresh.sndYn)
        assertTrue(stale.all { it.chkYn == DataSend.FAILED })
    }

    @Test
    fun `하이픈을 넣어 저장한 명령도 원래 프레임 그대로 보낸다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val plain = pendingCommand().sndRaw
        val row = pendingCommand().apply {
            sndRaw = plain.chunked(2).joinToString("-")
            sndDate = LocalDateTime.now(clock).format(SEND_DATE_FORMAT)
        }

        dispatcherOf(registry, repositoryOf(row), clock).dispatchPending()

        assertEquals(1, registry.sentPackets.size)
        assertEquals(DataSend.YES, row.sndYn)
        assertEquals(DataSend.NO, row.chkYn)
    }

    @Test
    fun `일괄 실패 확정으로 끝난 명령의 추적 정보도 오래되면 지운다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val row = pendingCommand().apply { sndDate = LocalDateTime.now(clock).format(SEND_DATE_FORMAT) }
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)
        dispatcher.dispatchPending()
        // 전송한 뒤 재전송을 기다리다가 일괄 UPDATE로 끝난 상황이다.
        row.chkYn = DataSend.FAILED

        clock.advance(Duration.ofSeconds(311))
        dispatcher.dispatchPending()

        val attempts = GateControlDispatcher::class.java.getDeclaredField("attempts")
            .apply { isAccessible = true }.get(dispatcher) as Map<*, *>
        assertTrue(attempts.isEmpty())
    }

    @Test
    fun `안전 창을 넘긴 제어 명령은 게이트가 접속해 있어도 보내지 않는다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        row.sndDate = LocalDateTime.now(clock).minusSeconds(31).format(SEND_DATE_FORMAT)

        val summary = dispatcherOf(registry, repositoryOf(row), clock).dispatchPending()

        assertEquals(0, summary.sent)
        assertEquals(DataSend.FAILED, row.chkYn)
    }

    @Test
    fun `원본 클라이언트가 하이픈을 넣어 저장한 제어 명령에도 안전 창을 적용한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand().apply { sndRaw = sndRaw.chunked(2).joinToString("-") }
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        row.sndDate = LocalDateTime.now(clock).minusSeconds(31).format(SEND_DATE_FORMAT)

        dispatcherOf(registry, repositoryOf(row), clock).dispatchPending()

        assertEquals(DataSend.FAILED, row.chkYn)
        assertTrue(registry.sentPackets.isEmpty())
    }

    @Test
    fun `재기동 전에 보낸 제어 명령은 ACK가 없어도 다시 보내지 않는다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val repository = repositoryOf(row)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        dispatcherOf(registry, repository, clock).dispatchPending()
        val restarted = dispatcherOf(registry, repository, clock)

        restarted.dispatchPending()
        clock.advance(Duration.ofSeconds(11))
        val summary = restarted.dispatchPending()

        assertEquals(1, summary.failed)
        assertEquals(DataSend.FAILED, row.chkYn)
        assertEquals(1, registry.sentPackets.size, "이미 실행됐을 수 있는 명령은 다시 보내면 안 된다")
    }

    @Test
    fun `재기동 전에 보낸 설정 명령은 ACK가 없으면 다시 보낸다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val offset = SpeedGateProtocolConstants.HeaderOffset.OBJECT_CODE * 2
        row.sndRaw = row.sndRaw.replaceRange(offset, offset + 2, "54")
        val repository = repositoryOf(row)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        dispatcherOf(registry, repository, clock).dispatchPending()
        val restarted = dispatcherOf(registry, repository, clock)

        restarted.dispatchPending()
        clock.advance(Duration.ofSeconds(11))
        restarted.dispatchPending()

        assertEquals(2, registry.sentPackets.size)
    }

    // ── 다른 서버가 보낸 명령 ─────────────────────────────────────────

    /** 다른 서버가 보내고 ACK를 기다리는 행. */
    private fun sentByOther(sndId: Long = 1, server: String = OTHER_SERVER): DataSend =
        pendingCommand(sndId = sndId).apply {
            sndYn = DataSend.YES
            sndServer = server
        }

    @Test
    fun `다른 서버가 보낸 명령은 ACK 대기 시간이 지나도 건드리지 않는다`() {
        // 미전송으로 되돌리면 게이트가 연결된 서버가 개폐·리셋을 한 번 더 보낸다.
        listOf(OTHER_SERVER, "").forEach { server ->
            val registry = RecordingRegistry()
            val row = sentByOther(server = server)
            val repository = repositoryOf(row)
            val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
            val dispatcher = dispatcherOf(registry, repository, clock)

            repeat(20) {
                val summary = dispatcher.dispatchPending()
                assertEquals(0, summary.retried + summary.failed)
                clock.advance(Duration.ofSeconds(11))
            }

            assertTrue(row.isAwaitingAck, "보낸 서버='$server'")
            verify(repository, never()).save(anyNonNull<DataSend>())
        }
    }

    @Test
    fun `보낸 서버가 끝내 처리하지 않은 명령은 다시 보내지 않고 실패로 확정한다`() {
        // 그대로 두면 같은 레인의 다음 명령이 영원히 막힌다.
        val registry = RecordingRegistry()
        val row = sentByOther()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(299))
        assertEquals(0, dispatcher.dispatchPending().failed)
        clock.advance(Duration.ofSeconds(2))
        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.failed)
        assertEquals(DataSend.YES, row.sndYn, "미전송으로 되돌리면 안 된다")
        assertEquals(DataSend.FAILED, row.chkYn)
        assertTrue(registry.sentPackets.isEmpty())
    }

    @Test
    fun `보낸 서버가 다시 보낸 명령은 대기 시간을 처음부터 센다`() {
        val registry = RecordingRegistry()
        val row = sentByOther()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(200))
        row.version += 1
        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(200))
        dispatcher.dispatchPending()

        assertTrue(row.isAwaitingAck)
    }

    @Test
    fun `게이트가 이 서버로 옮겨 오면 다른 서버가 보낸 제어 명령은 실패로 확정하고 레인을 비운다`() {
        val registry = RecordingRegistry()
        val row = sentByOther()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)
        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(60))
        connect(registry, "192.168.0.10")

        // 옮겨 오기 전에 지난 시간은 세지 않는다. 앞 서버가 받은 ACK가 아직 저장되는 중일 수 있다.
        assertEquals(0, dispatcher.dispatchPending().failed)
        clock.advance(Duration.ofSeconds(11))
        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.failed)
        assertEquals(DataSend.FAILED, row.chkYn)
        assertTrue(registry.sentPackets.isEmpty(), "이미 실행됐을 수 있는 명령은 다시 보내면 안 된다")
    }

    @Test
    fun `게이트가 이 서버로 옮겨 오면 다른 서버가 보낸 설정 명령은 이어서 보낸다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = sentByOther()
        val offset = SpeedGateProtocolConstants.HeaderOffset.OBJECT_CODE * 2
        row.sndRaw = row.sndRaw.replaceRange(offset, offset + 2, "54")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(11))
        dispatcher.dispatchPending()

        assertEquals(1, registry.sentPackets.size)
        assertEquals(localServerId, row.sndServer)
    }

    @Test
    fun `이 서버가 보낸 명령은 게이트가 끊겨 있어도 직접 정리한다`() {
        val registry = RecordingRegistry()
        val row = sentByOther(server = localServerId)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(11))

        assertEquals(1, dispatcher.dispatchPending().failed)
        assertEquals(DataSend.FAILED, row.chkYn)
    }

    @Test
    fun `안전 창은 설정 명령에 적용하지 않는다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        row.sndDate = LocalDateTime.now(clock).minusSeconds(31).format(SEND_DATE_FORMAT)
        val offset = SpeedGateProtocolConstants.HeaderOffset.OBJECT_CODE * 2
        row.sndRaw = row.sndRaw.replaceRange(offset, offset + 2, "54")

        val summary = dispatcherOf(registry, repositoryOf(row), clock).dispatchPending()

        assertEquals(1, summary.sent)
    }

    @Test
    fun `액터 대기열이 포화되어 전송이 거부되면 대기 상태를 유지한다`() {
        val registry = RecordingRegistry().apply { acceptSend = false }
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()

        assertTrue(row.isPending, "전송되지 않은 명령을 성공으로 기록하면 명령이 영구 유실된다")
    }

    @Test
    fun `원시 데이터가 깨진 명령은 즉시 실패로 확정한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand().apply { sndRaw = "ZZ-NOT-HEX" }
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()

        // 몇 번을 재시도해도 성공하지 않으므로 재시도 대상으로 남기지 않는다.
        assertEquals(DataSend.FAILED, row.chkYn)
        assertTrue(registry.sentPackets.isEmpty())
    }

    @Test
    fun `형식이 틀리거나 다른 레인을 가리키는 명령은 보내지 않고 실패로 확정한다`() {
        val valid = pendingCommand().sndRaw
        val broken = mapOf(
            "길이가 다름" to valid + "00",
            "끝 바이트가 다름" to valid.dropLast(2) + "00",
            "다른 레인" to pendingCommand(laneNo = 2).sndRaw,
        )
        for ((name, raw) in broken) {
            val registry = RecordingRegistry()
            connect(registry, "192.168.0.10")
            val row = pendingCommand().apply { sndRaw = raw }
            val dispatcher = dispatcherOf(registry, repositoryOf(row), MutableClock(Instant.parse("2026-08-10T03:00:00Z")))

            dispatcher.dispatchPending()

            assertEquals(DataSend.FAILED, row.chkYn, name)
            assertTrue(registry.sentPackets.isEmpty(), name)
        }
    }

    // ── 쿨다운(중복 물리 전송 방지) ──────────────────────────────────

    @Test
    fun `쿨다운 이내에는 같은 명령을 다시 전송하지 않는다`() {
        // 레거시 RESEND_GUARD 대응 — DB 갱신 지연 중 게이트가 반복 동작하는 사고를 막는다.
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        // 외부 요인으로 DB 갱신이 되돌아가 다시 대기 상태가 된 상황을 흉내낸다.
        row.sndYn = DataSend.NO
        clock.advance(Duration.ofSeconds(3))
        val second = dispatcher.dispatchPending()

        assertEquals(0, second.sent)
        assertEquals(1, registry.sentPackets.size, "쿨다운 이내에는 물리 전송이 한 번만 나가야 한다")
    }

    // ── ACK 확인 ─────────────────────────────────────────────────────

    @Test
    fun `장비 ACK가 도착하면 chk_yn을 Y로 확정한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.confirmed)
        assertEquals(DataSend.YES, row.chkYn)
    }

    @Test
    fun `리셋 명령은 장비 ACK를 확인한 뒤에만 장애를 해제한다`() {
        // 레거시는 전송 직후 해제해, 장비가 명령을 받지 못해도 화면에서 장애가 사라졌다.
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand(command = SpeedGateControlCommand.RESET_MOTOR)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val resolution = mock(GateFaultResolutionService::class.java)
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock, resolution)

        dispatcher.dispatchPending()
        verify(resolution, never()).resolveByResetCommand(anyString(), anyInt(), anyNonNull(), anyString())

        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        dispatcher.dispatchPending()

        verify(resolution).resolveByResetCommand(
            "192.168.0.10",
            1,
            SpeedGateControlCommand.RESET_MOTOR,
            "operator1",
        )
    }

    @Test
    fun `리셋이 아닌 명령은 ACK를 받아도 장애를 해제하지 않는다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand(command = SpeedGateControlCommand.OPEN)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val resolution = mock(GateFaultResolutionService::class.java)
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock, resolution)

        dispatcher.dispatchPending()
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        dispatcher.dispatchPending()

        verify(resolution, never()).resolveByResetCommand(anyString(), anyInt(), anyNonNull(), anyString())
    }

    // ── ACK 타임아웃 / 재전송 / 실패 확정 ────────────────────────────

    @Test
    fun `ACK 타임아웃이 지나면 재전송한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        assertEquals(1, registry.sentPackets.size)

        // 타임아웃(10초) + 쿨다운(5초)을 모두 넘긴다.
        clock.advance(Duration.ofSeconds(11))
        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.retried)
        assertEquals(2, registry.sentPackets.size, "ACK를 못 받았으면 다시 보내야 한다")
        assertEquals(DataSend.YES, row.sndYn)
    }

    @Test
    fun `최대 시도 횟수를 넘기면 실패로 확정하고 더 이상 보내지 않는다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        // 최초 전송 + 재전송 2회 = maxSendAttempts(3)
        repeat(3) {
            dispatcher.dispatchPending()
            clock.advance(Duration.ofSeconds(11))
        }
        assertEquals(3, registry.sentPackets.size)

        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.failed)
        assertEquals(DataSend.FAILED, row.chkYn)
        assertEquals(3, registry.sentPackets.size, "실패 확정 후에는 더 이상 전송하지 않는다")
    }

    @Test
    fun `같은 장비의 재전송은 한 레인씩 보내 응답하는 레인이 따로 확정되게 한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val first = pendingCommand(sndId = 1, laneNo = 1)
        val second = pendingCommand(sndId = 2, laneNo = 2)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(first, second), clock)

        dispatcher.dispatchPending()
        assertEquals(2, registry.sentPackets.size, "최초 전송은 묶어서 보낸다")

        clock.advance(Duration.ofSeconds(11))
        dispatcher.dispatchPending()
        assertEquals(3, registry.sentPackets.size)

        dispatcher.dispatchPending()
        assertEquals(3, registry.sentPackets.size, "재전송이 ACK 대기 중이면 같은 장비에 더 보내지 않는다")

        clock.advance(Duration.ofSeconds(11))
        dispatcher.dispatchPending()
        assertEquals(4, registry.sentPackets.size)
        assertEquals(DataSend.YES, second.sndYn, "아직 재전송하지 않은 레인이 먼저 나간다")
    }

    @Test
    fun `타임아웃 직전에는 재전송하지 않는다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val row = pendingCommand()
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(row), clock)

        dispatcher.dispatchPending()
        clock.advance(Duration.ofSeconds(9)) // ackTimeoutSeconds(10) 미만
        val summary = dispatcher.dispatchPending()

        assertEquals(0, summary.retried)
        assertEquals(1, registry.sentPackets.size)
    }

    @Test
    fun `ACK가 온 IP의 명령만 확정한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        connect(registry, "192.168.0.11")
        val first = pendingCommand(sndId = 1, dtlIp = "192.168.0.10")
        val second = pendingCommand(sndId = 2, dtlIp = "192.168.0.11")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(first, second), clock)

        dispatcher.dispatchPending()
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        dispatcher.dispatchPending()

        assertEquals(DataSend.YES, first.chkYn)
        assertEquals(DataSend.NO, second.chkYn, "다른 게이트의 ACK로 확정되면 안 된다")
    }

    @Test
    fun `같은 IP라도 ACK가 온 레인의 명령만 확정한다`() {
        // snd_id 기반 매칭이 프로토콜상 불가능해 (IP, 레인) 단위로 좁힌 것의 회귀 테스트.
        // 이전에는 IP만으로 매칭해 다중 레인 장비에서 다른 레인의 명령까지 함께 확인 처리됐다.
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val lane1 = pendingCommand(sndId = 1, dtlIp = "192.168.0.10", laneNo = 1)
        val lane2 = pendingCommand(sndId = 2, dtlIp = "192.168.0.10", laneNo = 2)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(lane1, lane2), clock)

        dispatcher.dispatchPending()
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        dispatcher.dispatchPending()

        assertEquals(DataSend.YES, lane1.chkYn)
        assertEquals(DataSend.NO, lane2.chkYn, "같은 IP라도 다른 레인의 ACK로 확정되면 안 된다")
    }

    @Test
    fun `전송 전에 도착한 오래된 ACK는 이후 새 명령을 허위로 확정하지 않는다`() {
        // Codex 적대적 리뷰 지적: purgeStaleAcks가 미매칭 ACK를 ackTimeoutSeconds*2까지
        // ackedLanes에 남겨두는데, 그 사이 같은 (IP, 레인)에 새 명령이 전송되면 이 오래된
        // ACK가 실제 장비 응답 없이 새 명령을 즉시 확정해버릴 수 있었다(리셋 명령이면 아직
        // 존재하는 장애까지 허위로 해제됨). ACK 시각이 명령의 실제 전송 시각보다 앞서면
        // 확정하지 않아야 한다.
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val repository = mock(DataSendRepository::class.java)
        val store = mutableListOf<DataSend>()
        org.mockito.Mockito.`when`(repository.findSendableCommands(anyNonNull(), anyInt()))
            .thenAnswer { store.filter { it.isPending } }
        org.mockito.Mockito.`when`(repository.findAwaitingAck(anyNonNull<Pageable>()))
            .thenAnswer { store.filter { it.isAwaitingAck } }
        org.mockito.Mockito.`when`(repository.save(anyNonNull<DataSend>()))
            .thenAnswer { it.arguments[0] }
        stubClaim(repository, store)
        val dispatcher = dispatcherOf(registry, repository, clock)

        // 1) 이전 명령의 뒤늦은/스퓨리어스 ACK가, 새 명령이 대기열에 들어오기도 전에 도착한다.
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        dispatcher.dispatchPending() // 매칭할 대기 명령이 없어 ackedLanes에 그대로 남는다.

        // 2) 그 뒤(오래된 ACK가 purgeStaleAcks 유예기간 안에 있는 동안) 진짜 새 명령이 전송된다.
        // ACK 시각과 전송 시각이 같으면 선후관계를 구분할 수 없으므로 시간을 흘려보낸다.
        clock.advance(Duration.ofSeconds(1))
        val row = pendingCommand(command = SpeedGateControlCommand.RESET_MOTOR)
        store += row
        val sendCycle = dispatcher.dispatchPending()
        assertEquals(1, sendCycle.sent)
        assertTrue(row.isAwaitingAck)

        // 3) 새 명령의 실제 ACK 없이도, 남아있던 오래된 ACK로 확정되면 안 된다.
        val staleCycle = dispatcher.dispatchPending()
        assertEquals(0, staleCycle.confirmed, "전송 전에 도착한 ACK로 새 명령이 확정되면 안 된다")
        assertTrue(row.isAwaitingAck, "장비의 실제 ACK를 받기 전까지는 확정되면 안 된다")

        // 4) 전송 이후에 도착한 진짜 ACK는 정상적으로 확정된다.
        clock.advance(Duration.ofSeconds(1))
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        val confirmedCycle = dispatcher.dispatchPending()
        assertEquals(1, confirmedCycle.confirmed)
        assertEquals(DataSend.YES, row.chkYn)
    }

    // ── 레인당 동시 in-flight 명령 1건 제한(Codex 어드버서리얼 리뷰) ──

    @Test
    fun `같은 레인에 명령이 2건 대기 중이면 첫 명령의 ACK가 확정될 때까지 두번째는 보내지 않는다`() {
        // ACK 프레임에 명령 식별자가 없어, 같은 레인에 2건이 동시에 ACK 대기 상태면 ACK 1건이
        // 아직 수행되지 않은 명령까지 함께 확정해 버릴 수 있다(리셋이면 장애 기록 오해제로 이어짐).
        // 레인당 in-flight를 1건으로 제한해 이 상황 자체가 생기지 않게 한다.
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        val first = pendingCommand(sndId = 1, command = SpeedGateControlCommand.OPEN)
        val second = pendingCommand(sndId = 2, command = SpeedGateControlCommand.RESET_MOTOR)
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))
        val dispatcher = dispatcherOf(registry, repositoryOf(first, second), clock)

        val firstCycle = dispatcher.dispatchPending()
        assertEquals(1, firstCycle.sent, "같은 레인의 두번째 명령은 함께 보내면 안 된다")
        assertEquals(1, registry.sentPackets.size)
        assertTrue(first.isAwaitingAck)
        assertTrue(second.isPending, "첫 명령이 ACK 확정되기 전까지는 대기 상태로 남아야 한다")

        // 첫 명령의 ACK가 도착해 확정되면, 그제서야 두번째 명령이 나간다.
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        val secondCycle = dispatcher.dispatchPending()

        assertEquals(DataSend.YES, first.chkYn)
        assertEquals(1, secondCycle.sent, "첫 명령 확정 후에는 두번째 명령을 보내야 한다")
        assertEquals(2, registry.sentPackets.size)
        assertTrue(second.isAwaitingAck)
    }

    // ── 다중 인스턴스 낙관적 잠금(3차 스프린트) ─────────────────────

    @Test
    fun `다른 인스턴스가 먼저 확정한 행은 낙관적 잠금 예외를 삼키고 다음 항목을 계속 처리한다`() {
        val registry = RecordingRegistry()
        connect(registry, "192.168.0.10")
        connect(registry, "192.168.0.11")
        val racedRow = pendingCommand(sndId = 1, dtlIp = "192.168.0.10")
        val healthyRow = pendingCommand(sndId = 2, dtlIp = "192.168.0.11")
        val clock = MutableClock(Instant.parse("2026-08-10T03:00:00Z"))

        val repository = mock(DataSendRepository::class.java)
        val store = mutableListOf(racedRow, healthyRow)
        org.mockito.Mockito.`when`(repository.findSendableCommands(anyNonNull(), anyInt()))
            .thenAnswer { store.filter { it.isPending } }
        org.mockito.Mockito.`when`(repository.findAwaitingAck(anyNonNull<Pageable>()))
            .thenAnswer { store.filter { it.isAwaitingAck } }
        stubClaim(repository, store)
        // racedRow 확인 저장만 다른 인스턴스가 먼저 처리한 것처럼 낙관적 잠금 예외를 던진다.
        org.mockito.Mockito.`when`(repository.save(anyNonNull<DataSend>())).thenAnswer { invocation ->
            val row = invocation.arguments[0] as DataSend
            if (row.sndId == racedRow.sndId && row.chkYn == DataSend.YES) {
                throw ObjectOptimisticLockingFailureException(DataSend::class.java, row.sndId!!)
            }
            row
        }

        val dispatcher = dispatcherOf(registry, repository, clock)
        dispatcher.dispatchPending()
        dispatcher.onDeviceControlAck("192.168.0.10", 1)
        dispatcher.onDeviceControlAck("192.168.0.11", 1)

        val summary = dispatcher.dispatchPending()

        assertEquals(1, summary.confirmed, "경합에서 진 행은 세지 않되, 나머지 한 건은 정상 확정돼야 한다")
        assertEquals(DataSend.YES, healthyRow.chkYn)
    }

    private fun isGateSettingRow(row: DataSend) = row.sndRaw.replace("-", "").drop(42).take(2).uppercase() == "4C"
}
