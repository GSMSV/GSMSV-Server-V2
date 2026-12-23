package com.gsmsv.api.team.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.service.DatabaseQuotaService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamMember
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TeamMemberServiceTest {
    private val teamRepository = mockk<TeamRepository>(relaxed = true)
    private val memberRepository = mockk<TeamMemberRepository>(relaxed = true)
    private val teamService = mockk<TeamService>()
    private val teamLoader = mockk<TeamLoader>()
    private val quotaService = mockk<DatabaseQuotaService>()
    private val notificationSender = mockk<NotificationSender>(relaxed = true)
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val userService = mockk<UserService>(relaxed = true)
    private val service =
        TeamMemberService(
            teamRepository,
            memberRepository,
            teamService,
            teamLoader,
            quotaService,
            notificationSender,
            auditRecorder,
            userService,
        )
    private val actor = UserActor("user-a1b2c3d4e5f6")
    private val team = Team("team-c3d4e5f6g7h8", "학교팀", TeamStatus.APPROVED)

    @Test
    fun `팀장은 팀에서 제외할 수 없다`() {
        every { teamLoader.load(actor, team.id, Action.REMOVE_MEMBER, teamService) } returns team
        every { memberRepository.findByIdAndTeamId("mbr-b2c3d4e5f6g7", team.id) } returns
            TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.LEADER)

        val exception = assertFailsWith<BusinessException> { service.removeMember(actor, team.id, "mbr-b2c3d4e5f6g7") }

        assertEquals(ErrorCode.CANNOT_REMOVE_LEADER, exception.errorCode)
        verify(exactly = 0) { memberRepository.delete(any()) }
    }

    @Test
    fun `마지막 팀원은 탈퇴할 수 없다`() {
        every { teamLoader.load(actor, team.id, Action.LEAVE_TEAM, teamService) } returns team
        every { memberRepository.findByTeamIdAndUserId(team.id, actor.userId) } returns
            TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.MEMBER)
        every { memberRepository.findAllByTeamId(team.id) } returns
            listOf(TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.MEMBER))

        val exception = assertFailsWith<BusinessException> { service.leaveTeam(actor, team.id) }

        assertEquals(ErrorCode.LAST_TEAM_MEMBER, exception.errorCode)
        verify(exactly = 0) { memberRepository.delete(any()) }
    }

    @Test
    fun `팀장이 탈퇴하면 남은 DevOps를 팀장으로 바꾼다`() {
        val leader = TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.LEADER)
        val devops = TeamMember("mbr-d4e5f6g7h8j9", team.id, "user-e5f6g7h8j9k2", TeamRole.DEVOPS)
        every { teamLoader.load(actor, team.id, Action.LEAVE_TEAM, teamService) } returns team
        every { memberRepository.findByTeamIdAndUserId(team.id, actor.userId) } returns leader
        every { memberRepository.findAllByTeamId(team.id) } returns listOf(leader, devops)
        every { userService.findById(devops.userId) } returns mockk<User>(relaxed = true).also { every { it.name } returns "홍길동" }
        every { memberRepository.flush() } answers {
            assertEquals(TeamRole.LEADER, leader.role)
            assertEquals(TeamRole.DEVOPS, devops.role)
        }

        service.leaveTeam(actor, team.id)

        assertEquals(TeamRole.LEADER, devops.role)
        verify { memberRepository.delete(leader) }
        verify { memberRepository.flush() }
        verify {
            auditRecorder.record(
                actor,
                AuditEventType.TEAM_LEADER_TRANSFERRED,
                team.id,
                mapOf("member_id" to devops.id),
            )
        }
        verify {
            notificationSender.send(
                Owner.Team(team.id),
                match {
                    it.category == NotificationCategory.TEAM_LEADER_TRANSFERRED &&
                        it.body == "홍길동 님이 새 팀장이 되었습니다."
                },
            )
        }
    }

    @Test
    fun `멤버 역할 변경은 요청한 동작과 대상 사용자를 로더에 넘긴다`() {
        val member = TeamMember("mbr-b2c3d4e5f6g7", team.id, "user-e5f6g7h8j9k2", TeamRole.MEMBER)
        every {
            teamLoader.loadForRoleChange<Team, TeamMember>(
                actor,
                team.id,
                Action.REVOKE_DEVOPS,
                Action.GRANT_DEVOPS,
                teamService,
                member.id,
                any(),
                any(),
                any(),
            )
        } returns (team to member)

        val response = service.changeRole(actor, team.id, member.id, "devops")

        assertEquals("devops", response.role)
        assertEquals(TeamRole.DEVOPS, member.role)
        verify {
            auditRecorder.record(actor, AuditEventType.TEAM_DEVOPS_GRANTED, team.id, mapOf("member_id" to member.id))
        }
    }

    @Test
    fun `팀장 역할은 역할 변경 API로 바꿀 수 없다`() {
        val leader = TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.LEADER)
        every {
            teamLoader.loadForRoleChange<Team, TeamMember>(
                actor,
                team.id,
                Action.REVOKE_DEVOPS,
                Action.REVOKE_DEVOPS,
                teamService,
                leader.id,
                any(),
                any(),
                any(),
            )
        } returns (team to leader)

        val exception = assertFailsWith<BusinessException> { service.changeRole(actor, team.id, leader.id, "member") }

        assertEquals(ErrorCode.CONFLICT, exception.errorCode)
        assertEquals("팀장 역할은 팀장 이전 API로 변경해야 합니다.", exception.message)
        assertEquals(TeamRole.LEADER, leader.role)
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `팀장을 DevOps로 바꾸는 요청도 거절한다`() {
        val leader = TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.LEADER)
        every {
            teamLoader.loadForRoleChange<Team, TeamMember>(
                actor,
                team.id,
                Action.REVOKE_DEVOPS,
                Action.GRANT_DEVOPS,
                teamService,
                leader.id,
                any(),
                any(),
                any(),
            )
        } returns (team to leader)

        val exception = assertFailsWith<BusinessException> { service.changeRole(actor, team.id, leader.id, "devops") }

        assertEquals(ErrorCode.CONFLICT, exception.errorCode)
        assertEquals("팀장 역할은 팀장 이전 API로 변경해야 합니다.", exception.message)
        assertEquals(TeamRole.LEADER, leader.role)
    }

    @Test
    fun `팀장이 이전하면 본인 역할은 member가 된다`() {
        val leader = TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.LEADER)
        val nextLeader = TeamMember("mbr-d4e5f6g7h8j9", team.id, "user-e5f6g7h8j9k2", TeamRole.DEVOPS)
        every { teamLoader.load(actor, team.id, Action.TRANSFER_LEADER, teamService) } returns team
        every { memberRepository.findAllByTeamId(team.id) } returns listOf(leader, nextLeader)
        every { memberRepository.findByIdAndTeamId(nextLeader.id, team.id) } returns nextLeader
        every { memberRepository.findByTeamIdAndUserId(team.id, actor.userId) } returns leader
        every { memberRepository.flush() } answers {
            assertEquals(TeamRole.MEMBER, leader.role)
            assertEquals(TeamRole.DEVOPS, nextLeader.role)
        }

        val response = service.transferLeader(actor, team.id, nextLeader.id)

        assertEquals(nextLeader.id, response.leaderMemberId)
        assertEquals("member", response.myRole)
        assertEquals(TeamRole.MEMBER, leader.role)
        assertEquals(TeamRole.LEADER, nextLeader.role)
        verify { memberRepository.flush() }
        verify {
            auditRecorder.record(actor, AuditEventType.TEAM_LEADER_TRANSFERRED, team.id, mapOf("member_id" to nextLeader.id))
        }
    }

    @Test
    fun `팀원이 아닌 관리자가 이전하면 my_role은 null이다`() {
        val admin = AdminActor("user-e5f6g7h8j9k2")
        val leader = TeamMember("mbr-b2c3d4e5f6g7", team.id, actor.userId, TeamRole.LEADER)
        val nextLeader = TeamMember("mbr-d4e5f6g7h8j9", team.id, "user-e5f6g7h8j9k2", TeamRole.DEVOPS)
        every { teamLoader.load(admin, team.id, Action.TRANSFER_LEADER, teamService) } returns team
        every { memberRepository.findAllByTeamId(team.id) } returns listOf(leader, nextLeader)
        every { memberRepository.findByIdAndTeamId(nextLeader.id, team.id) } returns nextLeader
        every { memberRepository.findByTeamIdAndUserId(team.id, admin.userId) } returns null

        val response = service.transferLeader(admin, team.id, nextLeader.id)

        assertEquals(null, response.myRole)
        assertEquals(TeamRole.MEMBER, leader.role)
        assertEquals(TeamRole.LEADER, nextLeader.role)
    }

    @Test
    fun `형식이 잘못된 멤버 id는 DB 조회 전에 거절한다`() {
        val exception = assertFailsWith<BusinessException> { service.removeMember(actor, team.id, "invalid") }

        assertEquals(ErrorCode.INVALID_RESOURCE_ID, exception.errorCode)
        verify(exactly = 0) { teamRepository.findByIdForUpdate(any()) }
    }
}
