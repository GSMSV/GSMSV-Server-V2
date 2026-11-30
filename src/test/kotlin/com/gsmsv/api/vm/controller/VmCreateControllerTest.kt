package com.gsmsv.api.vm.controller

import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.vm.dto.CreateVmRequest
import com.gsmsv.api.vm.service.VmCommandService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals

class VmCreateControllerTest {
    private val commandService = mockk<VmCommandService>()
    private val teamService = mockk<TeamService>()
    private val memberships = mockk<TeamMembershipReader>()
    private val loader = TeamLoader(AuthorizationPolicy(memberships), mockk<AuthorizationAuditLogger>(relaxed = true))
    private val controller = VmCreateController(commandService, loader, teamService)
    private val user = AuthenticatedUser(USER_ID, Role.USER)
    private val request = CreateVmRequest("주문 서버", "ubuntu-24.04", 2, 4, 20, "주문 API 운영")

    @Test
    fun `개인 VM은 로더 없이 요청자 본인 앞으로 만든다`() {
        every { commandService.createPersonalVm(user, request) } returns mockk()

        controller.createPersonalVm(user, request)

        verify { commandService.createPersonalVm(user, request) }
    }

    @Test
    fun `승인된 팀은 팀장과 DevOps가 VM을 만들 수 있다`() {
        val team = Team(TEAM_ID, "팀", TeamStatus.APPROVED)
        every { teamService.findById(TEAM_ID) } returns team
        every { commandService.createTeamVm(user, team, request) } returns mockk()

        for (role in listOf(TeamRole.LEADER, TeamRole.DEVOPS)) {
            every { memberships.findRole(TEAM_ID, USER_ID) } returns role
            controller.createTeamVm(user, TEAM_ID, request)
        }

        verify(exactly = 2) { commandService.createTeamVm(user, team, request) }
    }

    @Test
    fun `일반 팀원은 403이고 팀원이 아니면 404다`() {
        every { teamService.findById(TEAM_ID) } returns Team(TEAM_ID, "팀", TeamStatus.APPROVED)

        every { memberships.findRole(TEAM_ID, USER_ID) } returns TeamRole.MEMBER
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows<BusinessException> { controller.createTeamVm(user, TEAM_ID, request) }.errorCode)

        every { memberships.findRole(TEAM_ID, USER_ID) } returns null
        assertEquals(
            ErrorCode.RESOURCE_NOT_FOUND,
            assertThrows<BusinessException> { controller.createTeamVm(user, TEAM_ID, request) }.errorCode,
        )
        verify(exactly = 0) { commandService.createTeamVm(any(), any(), any()) }
    }

    @Test
    fun `승인 대기와 거절 팀은 관리자도 VM을 만들 수 없다`() {
        val admin = AuthenticatedUser(USER_ID, Role.ADMIN)
        for (status in listOf(TeamStatus.PENDING, TeamStatus.REJECTED)) {
            every { teamService.findById(TEAM_ID) } returns Team(TEAM_ID, "팀", status)
            val error = assertThrows<BusinessException> { controller.createTeamVm(admin, TEAM_ID, request) }
            assertEquals(ErrorCode.TEAM_NOT_APPROVED, error.errorCode)
        }
        verify(exactly = 0) { commandService.createTeamVm(any(), any(), any()) }
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
    }
}
