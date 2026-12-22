package kr.co.securance.secuhub.server.tcp

import kotlinx.coroutines.runBlocking
import kr.co.securance.secuhub.protocol.DeviceConfigCodec
import kr.co.securance.secuhub.server.connection.GateConnectionRegistry
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 연결된 게이트에 로그를 주기적으로 요청한다. 펌웨어 지원이 확인되지 않아 기본은 꺼 둔다
 * (원본 GateControl의 `REQ_LOG_ENABLE` 기본값과 같다).
 */
@Component
@ConditionalOnProperty(prefix = "securance.gate-log", name = ["request-enabled"], havingValue = "true")
class GateLogRequester(private val registry: GateConnectionRegistry) {

    @Scheduled(fixedDelayString = "\${securance.gate-log.request-interval-ms:5000}")
    fun request() = runBlocking {
        val packet = DeviceConfigCodec.buildLogRequest()
        registry.allConnections().forEach { registry.sendToConnection(it.dtlIp, packet) }
        Unit
    }
}
