package kr.co.securance.secuhub.web.dashboard

import com.sun.management.OperatingSystemMXBean
import kr.co.securance.secuhub.web.license.ClientRegistry
import kr.co.securance.secuhub.web.license.LicenseService
import org.springframework.stereotype.Service
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.roundToInt

/** 서버 PC 자원 사용률(%). 읽지 못한 값은 null이다. */
data class HostStatus(val cpu: Int?, val memory: Int?, val disk: Int?)

/** 대시보드의 접속 클라이언트·서버 PC·서버 문제 값. 권한 범위와 무관해 모든 사용자에게 같다. */
data class SystemStatus(
    val clients: Int,
    val maxClients: Int,
    val host: HostStatus,
    val licenseProblem: String? = null,
) {
    val problems: List<String>
        get() = buildList {
            licenseProblem?.let(::add)
            if (clients >= maxClients) add("등록 클라이언트가 한도($maxClients)에 도달했습니다")
            listOf("CPU" to host.cpu, "메모리" to host.memory, "디스크" to host.disk).forEach { (name, percent) ->
                if (percent != null && percent >= BUSY_PERCENT) add("$name 사용률 $percent%")
            }
        }

    private companion object {
        const val BUSY_PERCENT = 90
    }
}

@Service
class SystemStatusService(
    private val licenseService: LicenseService,
    private val clientRegistry: ClientRegistry,
) {
    fun load(): SystemStatus {
        val license = licenseService.status()
        return SystemStatus(clientRegistry.registered().size, license.maxClients, host(), license.problem)
    }

    private fun host(): HostStatus {
        val os = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
        val disk = File(".").absoluteFile
        return HostStatus(
            cpu = os?.cpuLoad?.takeIf { it >= 0 }?.let { (it * 100).roundToInt() },
            memory = os?.let { percent(it.totalMemorySize - it.freeMemorySize, it.totalMemorySize) },
            disk = percent(disk.totalSpace - disk.usableSpace, disk.totalSpace),
        )
    }

    private fun percent(used: Long, total: Long): Int? = if (total > 0) (used * 100.0 / total).roundToInt() else null
}
