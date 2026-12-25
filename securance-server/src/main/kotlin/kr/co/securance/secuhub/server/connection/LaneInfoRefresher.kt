package kr.co.securance.secuhub.server.connection

import kotlinx.coroutines.runBlocking
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 접속 중인 게이트의 장비 정보(위치·그룹·타입·레인)가 바뀌면 연결을 끊어 다시 접속하게 한다.
 * 캐시만 바꾸면 `tb_net_state`의 이전 위치·그룹 행이 온라인으로 남으므로, 기존 접속 해제 절차를 그대로 탄다.
 */
@Component
class LaneInfoRefresher(
    private val registry: GateConnectionRegistry,
    private val gateDetailRepository: GateDetailRepository,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${securance.server.lane-info-check-ms:30000}")
    fun refresh() = runBlocking {
        var consecutiveFailures = 0
        for (state in registry.allConnections().toList()) {
            // 조회 실패는 다음 주기에 다시 본다 — 확인하지 못했다고 연결을 끊지 않는다.
            val current = try {
                gateDetailRepository.findLaneInfoByDtlIp(state.dtlIp).also { consecutiveFailures = 0 }
            } catch (ex: Exception) {
                consecutiveFailures++
                logger.warn("게이트[{}] 장비 정보 확인 실패: {}", state.dtlIp, ex.toString())
                // DB 장애 때 게이트마다 연결 대기 시간(5초)을 다 쓰면, 같은 스케줄 스레드를 쓰는
                // 대시보드 갱신과 알림까지 몇 분에서 몇십 분씩 멈춘다.
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    logger.warn("장비 정보 확인이 {}번 연속 실패해 나머지 게이트는 다음 주기에 확인합니다.", consecutiveFailures)
                    break
                }
                continue
            }
            if (current.toSet() != state.laneInfo.toSet()) {
                logger.info("게이트[{}] 장비 정보가 바뀌어 연결을 다시 맺습니다.", state.dtlIp)
                registry.closeConnectionIfCurrent(state.dtlIp, state)
            }
        }
    }

    private companion object {
        /** 한 게이트의 자료 문제로 뒤 게이트까지 확인하지 못하는 일이 없도록 한 번 실패로는 멈추지 않는다. */
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
