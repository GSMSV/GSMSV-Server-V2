package com.gsmsv.api.global.authorization

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdParser

/**
 * 팀 전용 로더 (팀 id). 서비스 자원과 같은 규칙표로 판단하고, 모든 판단을 감사 로그로 남긴다.
 *
 * 팀 VM·데이터베이스 생성처럼 팀 앞으로 자원을 만드는 동작도 이 로더로 팀을 불러 판단한다.
 *
 * 팀 도메인에 [TeamMembershipReader] 구현이 생기면 Spring 빈으로 등록한다.
 */
class TeamLoader(
    private val policy: AuthorizationPolicy,
    private val auditLogger: AuthorizationAuditLogger,
) {
    /** 한 PUT에서 요청 role에 따라 다른 규칙표 동작을 적용한다. 대상은 권한 통과 뒤에 조회한다. */
    fun <T : TeamResource, M> loadForRoleChange(
        actor: Actor,
        teamId: String,
        declaredAction: Action,
        effectiveAction: Action,
        reader: TeamReader<T>,
        targetMemberId: String,
        resolveActorMemberId: (String, String) -> String?,
        resolveTarget: (String, String) -> M?,
        targetUserId: (M) -> String,
    ): Pair<T, M> {
        DeclaredPermission.verify(declaredAction)
        require(effectiveAction == Action.GRANT_DEVOPS || effectiveAction == Action.REVOKE_DEVOPS) {
            "팀원 역할 변경에는 DevOps 부여 또는 회수 동작만 쓸 수 있습니다."
        }
        IdParser.requireTeamId(teamId)
        IdParser.requireTeamMemberId(targetMemberId)

        val team = reader.findById(teamId)
        if (team == null) {
            auditLogger.record(actor, effectiveAction, teamId, Decision.NotFound)
            throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        }
        val leaderDecision = policy.decide(actor, Owner.Team(team.id), Action.GRANT_DEVOPS)
        if (!leaderDecision.isAllowed && effectiveAction == Action.GRANT_DEVOPS) {
            auditLogger.record(actor, effectiveAction, team.id, leaderDecision)
            leaderDecision.throwIfDenied()
        }
        if (!leaderDecision.isAllowed) {
            val actorUserId = (actor as? RequestActor)?.userId
            val selfDecision =
                if (actorUserId == null) {
                    Decision.NotFound
                } else {
                    policy.decide(actor, Owner.Team(team.id), Action.REVOKE_DEVOPS, actorUserId)
                }
            if (!selfDecision.isAllowed) {
                auditLogger.record(actor, effectiveAction, team.id, selfDecision)
                selfDecision.throwIfDenied()
            }
            val actorMemberId = resolveActorMemberId(team.id, actorUserId ?: "")
            if (actorMemberId == null) {
                auditLogger.record(actor, effectiveAction, team.id, Decision.NotFound)
                throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
            }
            if (actorMemberId != targetMemberId) {
                val actorRole = (leaderDecision as? Decision.Forbidden)?.actorRole
                val decision = Decision.Forbidden(Action.REVOKE_DEVOPS.grant, actorRole)
                auditLogger.record(actor, effectiveAction, team.id, decision)
                decision.throwIfDenied()
            }
        }
        val target = resolveTarget(team.id, targetMemberId)
        if (target == null) {
            auditLogger.record(actor, effectiveAction, team.id, Decision.NotFound)
            throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        }
        val targetId = targetUserId(target)
        IdParser.requireUserId(targetId)
        val decision = policy.decide(actor, Owner.Team(team.id), effectiveAction, targetId)
        auditLogger.record(actor, effectiveAction, team.id, decision)
        decision.throwIfDenied()
        return team to target
    }

    /**
     * @param targetUserId 동작의 대상 팀원. [Grant.LEADER_OR_SELF_DEVOPS] 동작(DevOps 역할 회수)에서는 반드시 넘긴다
     * @throws BusinessException id 형식 오류는 400, 팀이 없거나 팀원이 아니면 404, 역할이 모자라거나 승인되지 않은 팀이면 403
     * @throws IllegalStateException 요청 안에서 엔드포인트의 [RequirePermission]과 다른 동작을 넘기면
     */
    fun <T : TeamResource> load(
        actor: Actor,
        teamId: String,
        action: Action,
        reader: TeamReader<T>,
        targetUserId: String? = null,
    ): T {
        DeclaredPermission.verify(action)
        require(action.grant != Grant.LEADER_OR_SELF_DEVOPS || targetUserId != null) {
            "$action 동작은 대상 사용자 id가 있어야 판단할 수 있습니다."
        }
        IdParser.requireTeamId(teamId)
        targetUserId?.let { IdParser.requireUserId(it) }

        val team = reader.findById(teamId)
        if (team == null) {
            auditLogger.record(actor, action, teamId, Decision.NotFound)
            throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        }
        var decision = policy.decide(actor, Owner.Team(team.id), action, targetUserId)
        // 승인 여부는 권한이 있는 사람에게만 알린다. 팀 밖 사람은 404, 역할이 모자란 사람은 403(권한)이 먼저다
        if (decision.isAllowed && action.requiresApprovedTeam && !team.approved) {
            decision = Decision.TeamNotApproved
        }
        auditLogger.record(actor, action, team.id, decision)
        decision.throwIfDenied()
        return team
    }
}
