package kr.co.securance.secuhub.server.connection

import jakarta.annotation.PostConstruct
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.server.control.localServerId
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 비정상 종료하면 `tb_net_state`에 온라인이 남는다. 연결을 받기 전에 **이 서버가 기록한 행만**
 * 오프라인으로 돌린다 — 다른 인스턴스의 연결 상태는 건드리지 않는다.
 */
@Component("netStateStartupReset")
class NetStateStartupReset(private val netStateRepository: NetStateRepository) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostConstruct
    fun reset() {
        // DB가 잠시 안 되더라도 기동은 막지 않는다.
        runCatching { netStateRepository.markOfflineByServerIp(localServerId) }
            .onSuccess { if (it > 0) log.info("기동 초기화: 온라인으로 남아 있던 {}건을 오프라인 처리했습니다.", it) }
            .onFailure { log.warn("기동 시 연결 상태 초기화 실패", it) }
    }
}
