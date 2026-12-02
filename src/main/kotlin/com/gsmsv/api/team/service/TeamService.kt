package com.gsmsv.api.team.service

import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamMember
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

data class MyTeamSummary(
    val id: String,
    val name: String,
    val status: TeamStatus,
    val role: TeamRole,
)

@Service
class TeamService(
    private val teamRepository: TeamRepository,
    private val teamMemberRepository: TeamMemberRepository,
) : TeamReader<Team>,
    TeamMembershipReader {
    @Transactional(readOnly = true)
    override fun findById(id: String): Team? = teamRepository.findById(id).orElse(null)

    @Transactional
    fun findByIdForUpdate(id: String): Team? = teamRepository.findByIdForUpdate(id)

    @Transactional(readOnly = true)
    override fun findRole(
        teamId: String,
        userId: String,
    ): TeamRole? = teamMemberRepository.findByTeamIdAndUserId(teamId, userId)?.role

    @Transactional(readOnly = true)
    override fun findMemberships(userId: String): Map<String, TeamRole> =
        teamMemberRepository.findAllByUserId(userId).associate { it.teamId to it.role }

    @Transactional(readOnly = true)
    fun findMyTeamSummaries(userId: String): List<MyTeamSummary> {
        val memberships = teamMemberRepository.findAllByUserId(userId)
        if (memberships.isEmpty()) return emptyList()
        val teams = teamRepository.findAllById(memberships.map { it.teamId }).associateBy { it.id }
        return memberships.mapNotNull { member ->
            teams[member.teamId]?.let { team -> MyTeamSummary(team.id, team.name, team.status, member.role) }
        }
    }

    @Transactional(readOnly = true)
    fun sharesTeam(
        firstUserId: String,
        secondUserId: String,
    ): Boolean {
        val first = teamMemberRepository.findAllByUserId(firstUserId).map { it.teamId }.toSet()
        return teamMemberRepository.findAllByUserId(secondUserId).any { it.teamId in first }
    }

    /** 팀원 전원의 사용자 id. 알림처럼 팀 앞으로 온 일을 팀원에게 나눌 때 쓴다 */
    @Transactional(readOnly = true)
    fun findMemberUserIds(teamId: String): List<String> = teamMemberRepository.findAllByTeamId(teamId).map { it.userId }

    @Transactional(readOnly = true)
    fun findWebhookAlertRecipientUserIds(teamId: String): List<String> =
        teamMemberRepository
            .findAllByTeamId(teamId)
            .filter { it.role == TeamRole.LEADER || it.role == TeamRole.DEVOPS }
            .map { it.userId }

    /** 팀 id → 팀장 사용자 id. 팀장이 없는 팀은 결과에 없다 */
    @Transactional(readOnly = true)
    fun findLeaderUserIds(teamIds: Collection<String>): Map<String, String> =
        if (teamIds.isEmpty()) {
            emptyMap()
        } else {
            teamMemberRepository.findAllByTeamIdInAndRole(teamIds, TeamRole.LEADER).associate { it.teamId to it.userId }
        }

    @Transactional
    fun addMember(
        teamId: String,
        userId: String,
        role: TeamRole,
    ) {
        if (teamMemberRepository.existsByTeamIdAndUserId(teamId, userId)) {
            throw BusinessException(ErrorCode.ALREADY_MEMBER)
        }
        try {
            teamMemberRepository.saveAndFlush(TeamMember(IdGenerator.teamMemberId(), teamId, userId, role))
        } catch (_: DataIntegrityViolationException) {
            throw BusinessException(ErrorCode.ALREADY_MEMBER)
        }
    }

    @Transactional
    fun resubmit(
        team: Team,
        name: String?,
    ): Team {
        val normalizedName = name?.trim()
        if (normalizedName != null && normalizedName.codePointCount(0, normalizedName.length) !in 1..30) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("name", "팀 이름은 공백 제거 후 1~30자여야 합니다."))),
            )
        }
        if (team.status != TeamStatus.REJECTED) throw BusinessException(ErrorCode.CONFLICT)
        team.resubmit(normalizedName)
        return teamRepository.save(team)
    }
}
