package com.gsmsv.api.team.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PlatformLoader
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.TeamReader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.dto.AdminTeamLeaderResponse
import com.gsmsv.api.team.dto.AdminTeamStatusResponse
import com.gsmsv.api.team.dto.AdminTeamSummaryResponse
import com.gsmsv.api.team.dto.RejectedTeamResponse
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.user.service.UserService
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AdminTeamService(
    private val platformLoader: PlatformLoader,
    private val teamLoader: TeamLoader,
    private val teamService: TeamService,
    private val teamRepository: TeamRepository,
    private val teamMemberRepository: TeamMemberRepository,
    private val userService: UserService,
    private val invitationService: TeamInvitationService,
    private val notificationSender: NotificationSender,
    private val auditRecorder: AuditRecorder,
) {
    private val lockedTeamReader =
        object : TeamReader<Team> {
            override fun findById(id: String): Team? = teamService.findByIdForUpdate(id)
        }

    @Transactional(readOnly = true)
    fun list(
        actor: Actor,
        status: String?,
        page: CursorPageRequest,
    ): CursorPage<AdminTeamSummaryResponse> {
        platformLoader.authorize(actor, Action.ADMIN_TEAM_READ)
        val parsedStatus = status?.let(::parseStatus)
        val cursor = page.decodedCursor()
        val teams =
            teamRepository.findAdminPage(
                parsedStatus,
                cursor?.createdAt,
                cursor?.id,
                PageRequest.of(0, page.limit + 1),
            )
        if (teams.isEmpty()) return CursorPage(emptyList(), null)
        val counts =
            teamMemberRepository
                .countByTeamIds(teams.map(Team::id))
                .associate { it.getTeamId() to it.getMemberCount() }
        val leaders = teamService.findLeaderUserIds(teams.map(Team::id))
        val summaries = userService.findSummariesByIds(leaders.values)
        return CursorPage.of(teams, page.limit, { Cursor(it.createdAt, it.id) }) { team ->
            // 해체된 팀은 멤버십을 모두 지우므로 팀장이 없다
            val leader =
                if (team.status == TeamStatus.DISSOLVED) {
                    null
                } else {
                    val leaderId = checkNotNull(leaders[team.id]) { "팀장 멤버십이 없는 팀입니다: ${team.id}" }
                    checkNotNull(summaries[leaderId]) { "팀장 사용자를 찾을 수 없습니다: $leaderId" }
                }
            AdminTeamSummaryResponse(
                id = team.id,
                name = team.name,
                status = team.status.name.lowercase(),
                leader = leader?.let { AdminTeamLeaderResponse(it.name, it.email) },
                memberCount = counts[team.id] ?: 0,
                createdAt = team.createdAt,
            )
        }
    }

    @Transactional
    fun approve(
        actor: Actor,
        teamId: String,
    ): AdminTeamStatusResponse {
        val team = teamLoader.load(actor, teamId, Action.ADMIN_TEAM_APPROVE, lockedTeamReader)
        requirePending(team)
        team.approve()
        teamRepository.save(team)
        auditRecorder.record(actor, AuditEventType.TEAM_APPROVED, team.id)
        val leaderId = checkNotNull(teamService.findLeaderUserIds(listOf(team.id))[team.id])
        notificationSender.send(
            Owner.User(leaderId),
            NotificationMessage(
                NotificationCategory.TEAM_APPROVED,
                "팀 신청이 승인됐습니다",
                "${team.name} 팀을 사용할 수 있습니다.",
            ),
        )
        return AdminTeamStatusResponse(team.id, team.status.name.lowercase())
    }

    @Transactional
    fun reject(
        actor: Actor,
        teamId: String,
        reason: String,
    ): RejectedTeamResponse {
        val team = teamLoader.load(actor, teamId, Action.ADMIN_TEAM_REJECT, lockedTeamReader)
        requirePending(team)
        team.reject(reason)
        teamRepository.save(team)
        auditRecorder.record(actor, AuditEventType.TEAM_REJECTED, team.id)
        invitationService.cancelPendingForTeam(team.id)
        val leaderId = checkNotNull(teamService.findLeaderUserIds(listOf(team.id))[team.id])
        notificationSender.send(
            Owner.User(leaderId),
            NotificationMessage(
                NotificationCategory.TEAM_REJECTED,
                "팀 신청이 거절됐습니다",
                "${team.name} 팀의 거절 사유: $reason",
            ),
        )
        return RejectedTeamResponse(team.id, rejectionReason = reason)
    }

    private fun requirePending(team: Team) {
        if (team.status != TeamStatus.PENDING) throw BusinessException(ErrorCode.CONFLICT)
    }

    private fun parseStatus(value: String): String =
        value.takeIf { it in TEAM_STATUSES }?.uppercase()
            ?: throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("status", "팀 상태가 올바르지 않습니다."))),
            )

    private companion object {
        val TEAM_STATUSES = setOf("pending", "approved", "rejected", "dissolution_requested", "dissolving", "dissolved")
    }
}
