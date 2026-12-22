package kr.co.securance.secuhub.web.security

import jakarta.persistence.criteria.Predicate
import kr.co.securance.secuhub.domain.repository.AppUserRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import org.springframework.data.jpa.domain.Specification
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * 사용자의 위치·그룹 권한 범위(`tb_users.auth_loc`/`auth_grp`). 해석은 GateControl과 같다 —
 * 비었거나 `ALL`이면 제한 없음, 그 밖에는 쉼표로 구분한 ID 목록이며 두 축을 각각 적용한다.
 *
 * @property locIds null이면 위치 제한 없음.
 * @property grpIds null이면 그룹 제한 없음.
 */
data class AccessScope(val locIds: Set<Long>?, val grpIds: Set<Long>?) {
    val restricted: Boolean get() = locIds != null || grpIds != null

    fun allowsLocation(locId: Long?): Boolean = locIds == null || locId in locIds

    fun allows(locId: Long?, grpId: Long?): Boolean =
        allowsLocation(locId) && (grpIds == null || grpId in grpIds)

    /** [other]의 범위가 이 범위 안에 있는지. 제한된 사용자에게 `ALL`은 더 넓은 범위다. */
    fun covers(other: AccessScope): Boolean =
        (locIds == null || (other.locIds != null && locIds.containsAll(other.locIds))) &&
            (grpIds == null || (other.grpIds != null && grpIds.containsAll(other.grpIds)))

    companion object {
        val UNRESTRICTED = AccessScope(null, null)

        fun of(authLoc: String?, authGrp: String?) = AccessScope(parse(authLoc), parse(authGrp))

        // 숫자가 아닌 값은 버린다 — 모두 버려지면 빈 범위(아무것도 허용하지 않음)가 된다.
        private fun parse(value: String?): Set<Long>? {
            val text = value?.trim().orEmpty()
            if (text.isEmpty() || text.equals("ALL", ignoreCase = true)) return null
            return text.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()
        }
    }
}

/** 로그인한 사용자의 [AccessScope]와 그에 따른 검사. */
@Component
class AccessScopeProvider(
    private val userRepository: AppUserRepository,
    private val detailRepository: GateDetailRepository,
) {
    fun current(): AccessScope {
        val authentication = SecurityContextHolder.getContext().authentication
        // 로그인을 끈 설정의 익명 요청은 계정이 없을 뿐이며, 지워진 계정의 세션과 달리 전체가 열려야 한다.
        if (authentication == null || authentication is AnonymousAuthenticationToken) return AccessScope.UNRESTRICTED
        return scopeOf(authentication.name)
    }

    /** 요청 스레드 밖(실시간 push)에서 사용자 ID로 범위를 구한다. */
    fun scopeOf(userId: String): AccessScope {
        // 로그인 중에 계정이 지워진 세션은 범위가 전체로 넓어지면 안 된다.
        val user = userRepository.findById(userId).orElse(null) ?: return AccessScope(emptySet(), emptySet())
        return AccessScope.of(user.authLoc, user.authGrp)
    }

    fun require(locId: Long?, grpId: Long?) {
        if (!current().allows(locId, grpId)) throw AccessDeniedException("권한 범위를 벗어난 대상입니다.")
    }

    /** 위치 자체의 변경은 그 위치의 모든 그룹에 영향을 주므로 그룹 제한이 있으면 거부한다. */
    fun requireLocation(locId: Long?) {
        val scope = current()
        if (!scope.allowsLocation(locId) || scope.grpIds != null) throw AccessDeniedException("권한 범위를 벗어난 위치입니다.")
    }

    fun requireUnrestricted() {
        if (current().restricted) throw AccessDeniedException("전체 게이트에 적용되는 작업은 권한 범위 제한이 없는 사용자만 할 수 있습니다.")
    }

    /** 접근 가능한 `(dtl_ip, dtl_lane_no)` 목록. null이면 제한 없음. */
    @Transactional(readOnly = true)
    fun allowedLanes(): Set<Pair<String, Int>>? = lanesOf(current())

    /** [userId]가 접근 가능한 레인 목록. null이면 제한 없음. */
    @Transactional(readOnly = true)
    fun allowedLanesOf(userId: String): Set<Pair<String, Int>>? = lanesOf(scopeOf(userId))

    private fun lanesOf(scope: AccessScope): Set<Pair<String, Int>>? {
        if (!scope.restricted) return null
        return detailRepository.findAll()
            .filter { scope.allows(it.location.locId, it.group.grpId) }
            .mapTo(HashSet()) { it.dtlIp to it.dtlLaneNo }
    }

    /**
     * `dtlIp`/`dtlLaneNo` 속성을 가진 이력 엔티티를 권한 범위로 좁히는 조건. 이력의 `loc_id`/`grp_id`는
     * 0이거나 당시 값이 남아 있을 수 있어 현재 게이트 구성의 레인으로 판단한다.
     */
    fun <T : Any> laneSpecification(): Specification<T> = laneSpecification(allowedLanes())

    fun <T : Any> laneSpecification(lanes: Set<Pair<String, Int>>?): Specification<T> =
        AccessScopeSpecifications.lanes(lanes)
}

/** 레인 목록을 JPA 조건으로 바꾼다. null이면 제한 없음. */
object AccessScopeSpecifications {
    fun <T : Any> lanes(lanes: Set<Pair<String, Int>>?): Specification<T> =
        Specification { root, _, cb ->
            when {
                lanes == null -> cb.conjunction()
                lanes.isEmpty() -> cb.disjunction()
                else -> {
                    val perIp: List<Predicate> = lanes.groupBy({ it.first }, { it.second }).map { (ip, numbers) ->
                        cb.and(cb.equal(root.get<String>("dtlIp"), ip), root.get<Int>("dtlLaneNo").`in`(numbers))
                    }
                    cb.or(*perIp.toTypedArray())
                }
            }
        }
}
