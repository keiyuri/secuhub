package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.web.menu.MenuProvider
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.Test
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/** 그룹 관리 화면에서 DB의 그룹 배치도를 로컬 파일로 열어 보는 경로. */
@WebMvcTest(GateGroupController::class)
@Import(GateGroupController::class)
class GateGroupMapImageTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var cameraService: CameraAddressService

    @MockitoBean
    private lateinit var menuProvider: MenuProvider

    @MockitoBean
    private lateinit var locationService: GateLocationService

    @MockitoBean
    private lateinit var groupService: GateGroupService

    @MockitoBean
    private lateinit var imageStore: LocationImageStore

    private val location = GateLocation(locId = 1L, locName = "본관")

    @Test
    @WithMockUser
    fun `그림이 있는 그룹에만 배치도 링크를 보여 준다`() {
        `when`(groupService.findAllForManagement(null, false)).thenReturn(
            listOf(GateGroup(grpId = 1L, location = location, grpName = "정문"), GateGroup(grpId = 2L, location = location, grpName = "후문")),
        )
        `when`(imageStore.groupIdsWithImage()).thenReturn(setOf(1L))

        mockMvc.get("/gates/groups") { with(csrf()) }.andExpect {
            status { isOk() }
            content {
                string(allOf(containsString("/gates/groups/1/map-image"), not(containsString("/gates/groups/2/map-image"))))
            }
        }
    }

    @Test
    @WithMockUser
    fun `볼 수 있는 그룹의 배치도는 내려받은 파일로 보낸다`() {
        `when`(groupService.findByIdOrNull(1L)).thenReturn(GateGroup(grpId = 1L, location = location, grpName = "정문"))
        `when`(imageStore.resolveGroup(1L)).thenReturn("db-grp1-x.png")

        mockMvc.get("/gates/groups/1/map-image").andExpect { redirectedUrl("/loc-images/db-grp1-x.png") }
    }

    @Test
    @WithMockUser
    fun `볼 수 없는 그룹이나 그림이 없는 그룹은 404다`() {
        `when`(imageStore.resolveGroup(1L)).thenReturn("db-grp1-x.png")
        `when`(groupService.findByIdOrNull(2L)).thenReturn(GateGroup(grpId = 2L, location = location, grpName = "후문"))

        mockMvc.get("/gates/groups/1/map-image").andExpect { status { isNotFound() } }
        mockMvc.get("/gates/groups/2/map-image").andExpect { status { isNotFound() } }
    }
}
