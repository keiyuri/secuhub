package kr.co.securance.secuhub.web.dashboard

import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.web.gate.GateGroupService
import kr.co.securance.secuhub.web.gate.GateLocationService
import org.springframework.stereotype.Service

/** 지도 위젯의 그룹 1개. [left]/[top]은 이미지 기준 백분율이며 놓을 자리가 없으면 null이다. */
data class MapGroup(val grpId: Long, val name: String, val left: Double?, val top: Double?)

/** 지도 위젯의 위치 1곳. [imageName]이 null이면 [notice]에 이유가 있다. */
data class MapLocation(
    val locId: Long,
    val name: String,
    val imageName: String?,
    val notice: String?,
    val placed: List<MapGroup>,
    /** 지도에 놓을 수 없는 그룹. 장애가 가려지지 않도록 지도 아래에 따로 보여 준다. */
    val unplaced: List<MapGroup>,
)

/** 대시보드 지도 위젯의 고정 정보(이미지·좌표). 상태는 `/gates/locations/{id}/map/status`로 따로 읽는다. */
@Service
class DashboardMapService(
    private val locationService: GateLocationService,
    private val groupService: GateGroupService,
) {
    fun locations(): List<MapLocation> {
        val groups = groupService.findAllActiveByLocation(null).groupBy { it.location.locId }
        return locationService.findAllActive().sortedBy { it.locId }.map { toView(it, groups[it.locId].orEmpty()) }
    }

    private fun toView(location: GateLocation, groups: List<GateGroup>): MapLocation {
        val image = locationService.mapImageName(location)
        val width = location.locMapWidth ?: 0
        val height = location.locMapHeight ?: 0
        val notice = when {
            image == null && location.locMap.isNullOrBlank() -> "등록된 배치도 이미지가 없습니다."
            image == null -> "배치도 이미지 파일을 찾을 수 없습니다."
            width <= 0 || height <= 0 -> "배치도의 크기 정보가 없어 그룹 위치를 표시할 수 없습니다."
            else -> null
        }
        val (placed, unplaced) = groups.partition {
            // (0,0) 이하는 미배치다(GateGroup.grpX 참고).
            notice == null && !(it.grpX <= 0 && it.grpY <= 0)
        }
        return MapLocation(
            locId = requireNotNull(location.locId),
            name = location.locName,
            imageName = image.takeIf { notice == null },
            notice = notice,
            placed = placed.map {
                MapGroup(requireNotNull(it.grpId), it.grpName, percent(it.grpX, width), percent(it.grpY, height))
            },
            unplaced = unplaced.map { MapGroup(requireNotNull(it.grpId), it.grpName, null, null) },
        )
    }

    /** 이미지를 더 작은 것으로 바꾸면 좌표가 밖으로 나갈 수 있어, 마커가 사라지지 않게 가장자리에 붙인다. */
    private fun percent(value: Int, size: Int): Double = (value * 100.0 / size).coerceIn(0.0, 100.0)
}
