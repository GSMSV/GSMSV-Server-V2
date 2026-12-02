package com.gsmsv.api.team.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.PlatformLoader
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.TeamReader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AdminTeamServiceTest {
    private val platformLoader = mockk<PlatformLoader>(relaxed = true)
    private val teamLoader = mockk<TeamLoader>()
    private val teamService = mockk<TeamService>()
    private val teamRepository = mockk<TeamRepository>()
    private val teamMemberRepository = mockk<TeamMemberRepository>()
    private val userService = mockk<UserService>()
    private val invitationService = mockk<TeamInvitationService>(relaxed = true)
    private val notificationSender = mockk<NotificationSender>(relaxed = true)
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val service =
        AdminTeamService(
            platformLoader,
            teamLoader,
            teamService,
            teamRepository,
            teamMemberRepository,
            userService,
            invitationService,
            notificationSender,
            auditRecorder,
        )
    private val actor = UserActor("user-a1b2c3d4e5f6")
    private val team = Team("team-c3d4e5f6g7h8", "학교팀", TeamStatus.PENDING)

    @Test
    fun `승인 상태가 아닌 팀은 승인할 수 없다`() {
        team.approve()
        stubLockedTeam(Action.ADMIN_TEAM_APPROVE)

        val exception = assertFailsWith<BusinessException> { service.approve(actor, team.id) }

        assertEquals(ErrorCode.CONFLICT, exception.errorCode)
        verify { teamService.findByIdForUpdate(team.id) }
        verify(exactly = 0) { teamRepository.save(any()) }
    }

    @Test
    fun `승인 대기 팀을 승인하고 팀장에게 알리며 감사 기록을 남긴다`() {
        stubLockedTeam(Action.ADMIN_TEAM_APPROVE)
        every { teamRepository.save(team) } returns team
        every { teamService.findLeaderUserIds(listOf(team.id)) } returns mapOf(team.id to "user-a1b2c3d4e5f6")

        val response = service.approve(actor, team.id)

        assertEquals("approved", response.status)
        verify { auditRecorder.record(actor, AuditEventType.TEAM_APPROVED, team.id, emptyMap()) }
        verify {
            notificationSender.send(
                any(),
                match<NotificationMessage> { it.category == NotificationCategory.TEAM_APPROVED },
            )
        }
    }

    @Test
    fun `팀을 거절하고 미수락 초대를 취소한 뒤 팀장에게 사유를 알린다`() {
        stubLockedTeam(Action.ADMIN_TEAM_REJECT)
        every { teamService.findLeaderUserIds(listOf(team.id)) } returns mapOf(team.id to "user-a1b2c3d4e5f6")
        every { teamRepository.save(team) } returns team

        val response = service.reject(actor, team.id, "학교 이름 사용 불가")

        assertEquals("rejected", response.status)
        assertEquals("학교 이름 사용 불가", response.rejectionReason)
        verify { teamService.findByIdForUpdate(team.id) }
        verify { invitationService.cancelPendingForTeam(team.id) }
        verify { auditRecorder.record(actor, AuditEventType.TEAM_REJECTED, team.id, emptyMap()) }
        verify {
            notificationSender.send(
                any(),
                match<NotificationMessage> {
                    it.category == NotificationCategory.TEAM_REJECTED && it.body.contains("학교 이름 사용 불가")
                },
            )
        }
    }

    @Test
    fun `해체 관련 계약 상태를 DB enum 대소문자에 맞춰 조회한다`() {
        val statuses =
            mapOf(
                "dissolution_requested" to "DISSOLUTION_REQUESTED",
                "dissolving" to "DISSOLVING",
                "dissolved" to "DISSOLVED",
            )
        statuses.values.forEach { databaseStatus ->
            every { teamRepository.findAdminPage(databaseStatus, null, null, any()) } returns emptyList()
        }

        statuses.forEach { (apiStatus, databaseStatus) ->
            val response = service.list(actor, apiStatus, CursorPageRequest())

            assertEquals(emptyList(), response.items)
            verify { teamRepository.findAdminPage(databaseStatus, null, null, any()) }
        }
    }

    @Test
    fun `알 수 없는 팀 상태 필터는 입력 오류다`() {
        val exception = assertFailsWith<BusinessException> { service.list(actor, "unknown", CursorPageRequest()) }

        assertEquals(ErrorCode.VALIDATION_FAILED, exception.errorCode)
    }

    private fun stubLockedTeam(action: Action) {
        every { teamService.findByIdForUpdate(team.id) } returns team
        every { teamLoader.load(actor, team.id, action, any<TeamReader<Team>>(), null) } answers {
            arg<TeamReader<Team>>(3).findById(team.id)!!
        }
    }
}
