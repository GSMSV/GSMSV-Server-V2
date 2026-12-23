package com.gsmsv.api.team.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.service.DatabaseQuotaService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.domain.TeamMember
import com.gsmsv.api.team.dto.ChangeMemberRoleResponse
import com.gsmsv.api.team.dto.TransferLeaderResponse
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.user.service.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class TeamMemberService(
    private val teamRepository: TeamRepository,
    private val teamMemberRepository: TeamMemberRepository,
    private val teamService: TeamService,
    private val teamLoader: TeamLoader,
    private val databaseQuotaService: DatabaseQuotaService,
    private val notificationSender: NotificationSender,
    private val auditRecorder: AuditRecorder,
    private val userService: UserService,
) {
    @Transactional
    fun removeMember(
        actor: Actor,
        teamId: String,
        memberId: String,
    ) {
        IdParser.requireTeamMemberId(memberId)
        lockTeam(teamId)
        val team = teamLoader.load(actor, teamId, Action.REMOVE_MEMBER, teamService)
        val member = teamMemberRepository.findByIdAndTeamId(memberId, team.id) ?: notFound()
        if (member.role == TeamRole.LEADER) throw BusinessException(ErrorCode.CANNOT_REMOVE_LEADER)

        teamMemberRepository.delete(member)
        if (databaseQuotaService.teamDatabaseCount(team.id) > 0) {
            teamMemberRepository
                .findAllByTeamId(team.id)
                .filter { it.role == TeamRole.LEADER || it.role == TeamRole.DEVOPS }
                .forEach {
                    notificationSender.send(
                        Owner.User(it.userId),
                        NotificationMessage(
                            NotificationCategory.DATABASE_PASSWORD_ROTATE_RECOMMENDED,
                            "DB 비밀번호 교체 권장",
                            "팀원이 제외되어 팀 DB 비밀번호 교체를 권장합니다.",
                        ),
                    )
                }
        }
    }

    @Transactional
    fun leaveTeam(
        actor: Actor,
        teamId: String,
    ) {
        lockTeam(teamId)
        val team = teamLoader.load(actor, teamId, Action.LEAVE_TEAM, teamService)
        val member = teamMemberRepository.findByTeamIdAndUserId(team.id, actorUserId(actor)) ?: notFound()
        val remainingMembers = teamMemberRepository.findAllByTeamId(team.id).filterNot { it.id == member.id }
        if (remainingMembers.isEmpty()) throw BusinessException(ErrorCode.LAST_TEAM_MEMBER)

        if (member.role == TeamRole.LEADER) {
            val devops = remainingMembers.filter { it.role == TeamRole.DEVOPS }
            val successor = (devops.ifEmpty { remainingMembers }).random()
            teamMemberRepository.delete(member)
            teamMemberRepository.flush()
            successor.changeRole(TeamRole.LEADER)
            auditRecorder.record(
                actor,
                AuditEventType.TEAM_LEADER_TRANSFERRED,
                team.id,
                mapOf("member_id" to successor.id),
            )
            notificationSender.send(
                Owner.Team(team.id),
                NotificationMessage(
                    NotificationCategory.TEAM_LEADER_TRANSFERRED,
                    "팀장이 변경되었습니다",
                    "${userService.findById(successor.userId)?.name ?: "새 팀장"} 님이 새 팀장이 되었습니다.",
                ),
            )
        } else {
            teamMemberRepository.delete(member)
        }
    }

    @Transactional
    fun changeRole(
        actor: Actor,
        teamId: String,
        memberId: String,
        role: String,
    ): ChangeMemberRoleResponse {
        IdParser.requireTeamMemberId(memberId)
        val targetRole =
            when (role) {
                "devops" -> TeamRole.DEVOPS
                "member" -> TeamRole.MEMBER
                else -> throw BusinessException(ErrorCode.VALIDATION_FAILED)
            }
        lockTeam(teamId)
        val action = if (targetRole == TeamRole.DEVOPS) Action.GRANT_DEVOPS else Action.REVOKE_DEVOPS
        val (_, member) =
            teamLoader.loadForRoleChange(
                actor,
                teamId,
                Action.REVOKE_DEVOPS,
                action,
                teamService,
                memberId,
                { id, userId -> teamMemberRepository.findByTeamIdAndUserId(id, userId)?.id },
                teamMemberRepository::findByIdAndTeamId,
                TeamMember::userId,
            )
        if (member.role == TeamRole.LEADER) {
            throw BusinessException(
                ErrorCode.CONFLICT,
                message = "팀장 역할은 팀장 이전 API로 변경해야 합니다.",
            )
        }
        member.changeRole(targetRole)
        auditRecorder.record(
            actor,
            if (targetRole == TeamRole.DEVOPS) AuditEventType.TEAM_DEVOPS_GRANTED else AuditEventType.TEAM_DEVOPS_REVOKED,
            teamId,
            mapOf("member_id" to member.id),
        )
        return ChangeMemberRoleResponse(member.id, targetRole.name.lowercase())
    }

    @Transactional
    fun transferLeader(
        actor: Actor,
        teamId: String,
        memberId: String,
    ): TransferLeaderResponse {
        IdParser.requireTeamMemberId(memberId)
        lockTeam(teamId)
        val team = teamLoader.load(actor, teamId, Action.TRANSFER_LEADER, teamService)
        val currentLeader = teamMemberRepository.findAllByTeamId(team.id).firstOrNull { it.role == TeamRole.LEADER } ?: notFound()
        val nextLeader = teamMemberRepository.findByIdAndTeamId(memberId, team.id) ?: notFound()
        if (nextLeader.id == currentLeader.id) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("member_id", "현재 팀장 본인에게는 넘길 수 없습니다."))),
            )
        }

        currentLeader.changeRole(TeamRole.MEMBER)
        teamMemberRepository.flush()
        nextLeader.changeRole(TeamRole.LEADER)
        auditRecorder.record(
            actor,
            AuditEventType.TEAM_LEADER_TRANSFERRED,
            team.id,
            mapOf("member_id" to nextLeader.id),
        )
        notificationSender.send(
            Owner.Team(team.id),
            NotificationMessage(
                NotificationCategory.TEAM_LEADER_TRANSFERRED,
                "팀장이 변경되었습니다",
                "${nextLeader.id} 팀원이 새 팀장이 되었습니다.",
            ),
        )
        val actorMemberRole =
            (actor as? RequestActor)
                ?.userId
                ?.let { userId -> teamMemberRepository.findByTeamIdAndUserId(team.id, userId)?.role }
                ?.name
                ?.lowercase()
        return TransferLeaderResponse(nextLeader.id, actorMemberRole)
    }

    private fun lockTeam(teamId: String) {
        IdParser.requireTeamId(teamId)
        teamRepository.findByIdForUpdate(teamId)
    }

    private fun notFound(): Nothing = throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

    private fun actorUserId(actor: Actor): String = (actor as? RequestActor)?.userId ?: notFound()
}
