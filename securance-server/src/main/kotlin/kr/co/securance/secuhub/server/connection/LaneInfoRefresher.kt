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
        registry.allConnections().toList().forEach { state ->
            // 조회 실패는 다음 주기에 다시 본다 — 확인하지 못했다고 연결을 끊지 않는다.
            val current = runCatching { gateDetailRepository.findLaneInfoByDtlIp(state.dtlIp) }
                .onFailure { logger.warn("게이트[{}] 장비 정보 확인 실패", state.dtlIp, it) }
                .getOrNull() ?: return@forEach
            if (current.toSet() != state.laneInfo.toSet()) {
                logger.info("게이트[{}] 장비 정보가 바뀌어 연결을 다시 맺습니다.", state.dtlIp)
                registry.closeConnectionIfCurrent(state.dtlIp, state)
            }
        }
    }
}
