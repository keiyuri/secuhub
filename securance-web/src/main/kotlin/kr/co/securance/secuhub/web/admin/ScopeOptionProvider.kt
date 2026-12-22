package kr.co.securance.secuhub.web.admin

import kr.co.securance.secuhub.domain.repository.GateGroupRepository
import kr.co.securance.secuhub.domain.repository.GateLocationRepository
import kr.co.securance.secuhub.web.security.AccessScopeProvider
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

data class ScopeOption(val id: Long, val name: String)

data class ScopeOptions(val locations: List<ScopeOption>, val groups: List<ScopeOption>)

/** 사용자 화면의 위치·그룹 권한 선택지. 편집하는 관리자가 볼 수 있는 범위만 내준다. */
@Component
class ScopeOptionProvider(
    private val locationRepository: GateLocationRepository,
    private val groupRepository: GateGroupRepository,
    private val scopeProvider: AccessScopeProvider,
) {
    @Transactional(readOnly = true)
    fun options(): ScopeOptions {
        val scope = scopeProvider.current()
        val locations = locationRepository.findAll()
            .filter { scope.allowsLocation(it.locId) }
            .map { ScopeOption(requireNotNull(it.locId), it.locName) }
            .sortedBy { it.name }
        val names = locations.associate { it.id to it.name }
        val groups = groupRepository.findAll()
            .filter { scope.allows(it.location.locId, it.grpId) }
            .map { ScopeOption(requireNotNull(it.grpId), "${names[it.location.locId].orEmpty()} / ${it.grpName}") }
            .sortedBy { it.name }
        return ScopeOptions(locations, groups)
    }
}
