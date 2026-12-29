package kr.co.securance.secuhub.web.dashboard

import com.sun.management.OperatingSystemMXBean
import kr.co.securance.secuhub.web.license.ClientRegistry
import kr.co.securance.secuhub.web.license.LicenseService
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.roundToInt

/** 서버 PC 자원(%). [cpu]·[memory]는 사용률, [disk]는 저장 공간 여유율이다(SecurePro·GateControl과 같다). 읽지 못한 값은 null이다. */
data class HostStatus(val cpu: Int?, val memory: Int?, val disk: Int?)

/** 저장 공간 여유율(%)이 [caution] 미만이면 주의, [warning] 미만이면 경고로 게이지 색과 글자를 바꾼다. */
data class DiskThresholds(val caution: Int, val warning: Int) {
    companion object {
        /** 설정값을 0~100으로 맞추고, 경고 기준이 주의 기준을 넘으면 주의 기준으로 낮춘다. */
        fun of(caution: Int, warning: Int): DiskThresholds {
            val upper = caution.coerceIn(0, 100)
            return DiskThresholds(upper, warning.coerceIn(0, upper))
        }
    }
}

/** CPU·메모리 사용률(%)이 [caution]을 넘으면 주의, [warning]을 넘으면 경고로 게이지 색과 글자를 바꾼다. */
data class UsageThresholds(val caution: Int, val warning: Int) {
    companion object {
        /** 설정값을 0~100으로 맞추고, 경고 기준이 주의 기준보다 낮으면 주의 기준으로 올린다. */
        fun of(caution: Int, warning: Int): UsageThresholds {
            val lower = caution.coerceIn(0, 100)
            return UsageThresholds(lower, warning.coerceIn(lower, 100))
        }
    }
}

/** 대시보드의 접속 클라이언트·서버 PC·서버 문제 값. 권한 범위와 무관해 모든 사용자에게 같다. */
data class SystemStatus(
    val clients: Int,
    val maxClients: Int,
    val host: HostStatus,
    val licenseProblem: String? = null,
    val diskThresholds: DiskThresholds = DiskThresholds(40, 20),
    val usageThresholds: UsageThresholds = UsageThresholds(60, 80),
) {
    val cpuLevel: String? get() = usageLevel(host.cpu)

    val memoryLevel: String? get() = usageLevel(host.memory)

    private fun usageLevel(percent: Int?): String? = percent?.let {
        when {
            it > usageThresholds.warning -> "warning"
            it > usageThresholds.caution -> "caution"
            else -> null
        }
    }

    /** "warning" | "caution" | null(정상이거나 읽지 못함). */
    val diskLevel: String?
        get() = host.disk?.let {
            when {
                it < diskThresholds.warning -> "warning"
                it < diskThresholds.caution -> "caution"
                else -> null
            }
        }

    val problems: List<String>
        get() = buildList {
            licenseProblem?.let(::add)
            if (clients >= maxClients) add("등록 클라이언트가 한도($maxClients)에 도달했습니다")
            listOf("CPU" to host.cpu, "메모리" to host.memory).forEach { (name, percent) ->
                if (percent != null && percent >= BUSY_PERCENT) add("$name 사용률 $percent%")
            }
            host.disk?.takeIf { it <= LOW_FREE_PERCENT }?.let { add("저장 공간 여유율 $it%") }
        }

    private companion object {
        const val BUSY_PERCENT = 90
        const val LOW_FREE_PERCENT = 10
    }
}

@Service
class SystemStatusService(
    private val licenseService: LicenseService,
    private val clientRegistry: ClientRegistry,
    @Value("\${securance.dashboard.disk-caution-percent:40}") cautionPercent: Int = 40,
    @Value("\${securance.dashboard.disk-warning-percent:20}") warningPercent: Int = 20,
    @Value("\${securance.dashboard.usage-caution-percent:60}") usageCautionPercent: Int = 60,
    @Value("\${securance.dashboard.usage-warning-percent:80}") usageWarningPercent: Int = 80,
) {
    private val diskThresholds = DiskThresholds.of(cautionPercent, warningPercent)
    private val usageThresholds = UsageThresholds.of(usageCautionPercent, usageWarningPercent)

    fun load(): SystemStatus {
        val license = licenseService.status()
        return SystemStatus(clientRegistry.registered().size, license.maxClients, host(), license.problem, diskThresholds, usageThresholds)
    }

    private fun host(): HostStatus {
        val os = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
        val disk = File(".").absoluteFile
        return HostStatus(
            cpu = os?.cpuLoad?.takeIf { it >= 0 }?.let { (it * 100).roundToInt() },
            memory = os?.let { percent(it.totalMemorySize - it.freeMemorySize, it.totalMemorySize) },
            disk = percent(disk.usableSpace, disk.totalSpace),
        )
    }

    private fun percent(part: Long, total: Long): Int? = if (total > 0) (part * 100.0 / total).roundToInt() else null
}
