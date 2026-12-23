package com.gsmsv.api.global.authorization

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser

/**
 * 서비스 자원 로더 (GRN). 서비스 자원은 이 로더와 [listVisible]로만 꺼낸다 (22번 규칙).
 *
 * 팀 도메인에 [TeamMembershipReader] 구현이 생기면 Spring 빈으로 등록한다. 지금 등록하면 컨텍스트가 뜨지 않는다.
 */
class ServiceResourceLoader(
    private val policy: AuthorizationPolicy,
    private val auditLogger: AuthorizationAuditLogger,
) {
    /**
     * GRN으로 자원을 꺼내고 [action] 권한을 판단한다. 404·403 거부는 이유와 함께 로그 한 줄을 남긴다.
     *
     * @throws BusinessException GRN 형식·종류 오류는 400, 볼 수 없으면 404, 권한이 없으면 403
     * @throws IllegalStateException 요청 안에서 엔드포인트의 [RequirePermission]과 다른 동작을 넘기면
     */
    fun <T : OwnedResource> load(
        actor: Actor,
        grn: String,
        action: Action,
        reader: ServiceResourceReader<T>,
    ): T {
        DeclaredPermission.verify(action)
        val resourceId = GrnParser.parse(grn, reader.type)
        // 아래 로그의 grn은 파서를 통과한 값이라 줄바꿈 같은 문자가 들어갈 수 없다
        val resource =
            reader.findById(resourceId.value)
                ?: denyAsNotFound(actor, action, grn, DenialReason.RESOURCE_NOT_FOUND)
        // 요청 GRN의 소유자 칸은 믿지 않는다. DB 값으로 다시 만든 GRN과 통째로 같아야 한다
        if (GrnParser.format(resource.owner.id, resource.id) != grn) {
            denyAsNotFound(actor, action, grn, DenialReason.OWNER_MISMATCH)
        }
        val decision = policy.decide(actor, resource.owner, action)
        when (decision) {
            Decision.Allow -> Unit
            Decision.AllowAsAdmin -> auditLogger.record(actor, action, grn, decision)
            Decision.NotFound -> auditLogger.recordDenial(actor, action, grn, decision, DenialReason.NO_RELATION)
            is Decision.Forbidden -> auditLogger.recordDenial(actor, action, grn, decision, DenialReason.ROLE_LACKS_ACTION)
            Decision.TeamNotApproved -> auditLogger.recordDenial(actor, action, grn, decision, DenialReason.TEAM_NOT_APPROVED)
        }
        decision.throwIfDenied()
        return resource
    }

    /** [actor]가 볼 수 있는 자원 목록. 규칙표의 조회 권한으로 거른다. */
    fun <T : OwnedResource> listVisible(
        actor: Actor,
        reader: ServiceResourceReader<T>,
    ): List<T> {
        val owners = policy.visibleOwners(actor)
        if (owners == null) {
            if (actor is AdminActor) {
                auditLogger.record(actor, Action.VIEW, "list:${reader.type.prefix}", Decision.AllowAsAdmin)
            }
            return reader.findAll()
        }
        // 구현체가 다른 소유자의 자원을 섞어 돌려줘도 새지 않도록 한 번 더 거른다
        return reader.findAllByOwners(owners).filter { it.owner in owners }
    }

    /**
     * 목록을 [owner]의 자원으로만 좁힌다. [owner]가 [actor]가 볼 수 없는 소유자면 빈 목록이 아니라 404다
     * (존재 여부를 드러내지 않는다). 좁히는 것은 [listVisible] 결과 안에서만 한다.
     */
    fun <T : OwnedResource> listVisible(
        actor: Actor,
        reader: ServiceResourceReader<T>,
        owner: Owner?,
    ): List<T> {
        if (owner != null) {
            val visibleOwners = policy.visibleOwners(actor)
            if (visibleOwners != null && owner !in visibleOwners) {
                denyAsNotFound(actor, Action.VIEW, "list:${reader.type.prefix}:${owner.id}", DenialReason.NO_RELATION)
            }
        }
        val visible = listVisible(actor, reader)
        return if (owner == null) visible else visible.filter { it.owner == owner }
    }

    private fun denyAsNotFound(
        actor: Actor,
        action: Action,
        target: String,
        reason: DenialReason,
    ): Nothing {
        auditLogger.recordDenial(actor, action, target, Decision.NotFound, reason)
        throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
    }
}
