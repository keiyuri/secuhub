package kr.co.securance.secuhub.web.common

import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root
import kr.co.securance.secuhub.common.util.IpMaskingUtil

/**
 * 조회 화면의 IP 조건. 화면에는 `*.*.0.120`으로 보이므로 그 값을 그대로 넣어도 찾을 수 있게 한다.
 * 앞자리까지 아는 사용자는 전체 IP로 한 장비만 고를 수 있다.
 */
fun CriteriaBuilder.gateIpMatches(root: Root<*>, input: String): Predicate {
    val suffix = IpMaskingUtil.displayedSuffix(input) ?: return equal(root.get<String>("dtlIp"), input.trim())
    return like(root.get("dtlIp"), "%.$suffix")
}
