package com.gsmsv.api.team.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.dto.QuotaUsageResponse
import com.gsmsv.api.team.dto.TeamDetailResponse
import com.gsmsv.api.team.dto.TeamQuotaResponse
import com.gsmsv.api.team.dto.VmQuotaResponse
import com.gsmsv.api.team.service.TeamApiService
import com.gsmsv.api.team.service.TeamDissolutionService
import com.gsmsv.api.team.service.TeamInvitationService
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.team.service.TeamUsageService
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@ApiWebMvcTest(TeamController::class)
class TeamDetailControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean private lateinit var teamApiService: TeamApiService

    @MockkBean private lateinit var teamService: TeamService

    @MockkBean private lateinit var teamLoader: TeamLoader

    @MockkBean private lateinit var permissionsResolver: PermissionsResolver

    @MockkBean private lateinit var teamInvitationService: TeamInvitationService

    @MockkBean private lateinit var teamUsageService: TeamUsageService

    @MockkBean private lateinit var teamDissolutionService: TeamDissolutionService

    @Test
    fun `팀 상세의 VM 할당량은 계약대로 ram_gb와 ssd_gb로 돌려준다`() {
        val team = Team(TEAM_ID, "팀")
        every { teamLoader.load(UserActor(USER_ID), TEAM_ID, Action.VIEW, teamService) } returns team
        every { permissionsResolver.resolve(UserActor(USER_ID), team, any()) } returns emptyMap()
        every { teamApiService.getTeamDetail(USER_ID, team, any()) } returns response()

        mockMvc.get("/api/v2/teams/$TEAM_ID") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isOk() }
            jsonPath("$.quota.vm.vcpu.used") { value(4) }
            jsonPath("$.quota.vm.ram_gb.used") { value(8) }
            jsonPath("$.quota.vm.ram_gb.limit") { value(16) }
            jsonPath("$.quota.vm.ssd_gb.used") { value(40) }
            jsonPath("$.quota.vm.ssd_gb.limit") { value(60) }
            jsonPath("$.quota.vm.ram_gib") { doesNotHaveJsonPath() }
            jsonPath("$.quota.vm.ssd_gib") { doesNotHaveJsonPath() }
        }
    }

    private fun response() =
        TeamDetailResponse(
            id = TEAM_ID,
            name = "팀",
            status = "approved",
            rejectionReason = null,
            myRole = "leader",
            members = emptyList(),
            quota =
                TeamQuotaResponse(
                    VmQuotaResponse(
                        vcpu = QuotaUsageResponse(used = 4, limit = 8),
                        ramGb = QuotaUsageResponse(used = 8, limit = 16),
                        ssdGb = QuotaUsageResponse(used = 40, limit = 60),
                    ),
                ),
            permissions = emptyMap(),
        )

    private companion object {
        const val TEAM_ID = "team-4p8w2k9m1xza"
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
