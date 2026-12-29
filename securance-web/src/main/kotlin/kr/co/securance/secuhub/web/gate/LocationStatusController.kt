package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.repository.DataReceiveAnalysisRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.NetStateRepository
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** 지도 위 그룹 마커 1개의 현재 상태. */
data class GroupStatus(val grpId: Long, val total: Int, val offline: Int, val faults: Long, val alarms: Long = 0)

@Service
class LocationStatusService(
    private val detailRepository: GateDetailRepository,
    private val netStateRepository: NetStateRepository,
    private val analysisRepository: DataReceiveAnalysisRepository,
    private val scopeProvider: AccessScopeProvider,
) {
    @Transactional(readOnly = true)
    fun statusOf(locId: Long): List<GroupStatus> {
        val scope = scopeProvider.current()
        val gates = detailRepository.findByLocation_LocIdAndUseYnTrue(locId)
            .filter { !scope.restricted || scope.allows(locId, it.group.grpId) }
            .groupBy { requireNotNull(it.group.grpId) }
        if (gates.isEmpty()) return emptyList()

        val online = netStateRepository.findByIdGrpIdIn(gates.keys)
            .filter { it.isOnline }
            .mapTo(HashSet()) { it.id.dtlIp to it.id.dtlLaneNo }
        // 장애는 최근 7일의 미해결 건만 본다(SecurePro 지도 기준).
        val from = LocalDate.now().minusDays(7).format(DateTimeFormatter.BASIC_ISO_DATE) + "0000"
        val faults = analysisRepository.countOpenFaultsByGroup(gates.keys, from)
            .associate { (it[0] as Number).toLong() to (it[1] as Number).toLong() }

        val alarms = analysisRepository.countOpenAlarmsByGroup(gates.keys, from)
            .associate { (it[0] as Number).toLong() to (it[1] as Number).toLong() }

        return gates.mapNotNull { (grpId, details) ->
            // 분석을 끈 장치는 대시보드 배너도 세지 않는다. 남는 장치가 없으면 "정상"으로 보이지 않게 뺀다.
            val lanes = details.filter { it.analysisYn }
            val open = faults[grpId] ?: 0
            val alarm = alarms[grpId] ?: 0
            if (lanes.isEmpty() && open == 0L && alarm == 0L) return@mapNotNull null
            GroupStatus(grpId, lanes.size, lanes.count { (it.dtlIp to it.dtlLaneNo) !in online }, open, alarm)
        }
    }
}

@RestController
class LocationStatusController(private val statusService: LocationStatusService) {
    @GetMapping("/gates/locations/{locId}/map/status")
    fun status(@PathVariable locId: Long): List<GroupStatus> = statusService.statusOf(locId)
}
