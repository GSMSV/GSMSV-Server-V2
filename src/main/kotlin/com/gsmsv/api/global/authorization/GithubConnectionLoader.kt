package com.gsmsv.api.global.authorization

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdParser

/**
 * GitHub 연결 로더 (연결 id). 연결에는 GRN이 없어 [OperationLoader]처럼 DB의 소유자로 바로 판단한다
 * (Contracts-V2 `openapi/github.yaml`).
 *
 * [GithubConnectionRecord.connectedByUserId]를 [Grant.LEADER_OR_DEVOPS_OR_SELF] 판단의 대상으로 넘긴다.
 * 그래서 팀 연결은 팀장·DevOps 또는 그 연결을 시작한 사람이 끊을 수 있다(역할이 바뀌어도 같다. 팀을 나간 사람은 404가 된다).
 */
class GithubConnectionLoader(
    private val policy: AuthorizationPolicy,
    private val auditLogger: AuthorizationAuditLogger,
) {
    /**
     * @throws BusinessException id 형식 오류는 400, 연결이 없거나 볼 수 없으면 404, 권한이 없으면 403
     * @throws IllegalStateException 요청 안에서 엔드포인트의 [RequirePermission]과 다른 동작을 넘기면
     */
    fun <T : GithubConnectionRecord> load(
        actor: Actor,
        connectionId: String,
        action: Action,
        reader: GithubConnectionReader<T>,
    ): T {
        DeclaredPermission.verify(action)
        IdParser.requireGithubConnectionId(connectionId)
        val connection = reader.findById(connectionId) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        val decision = policy.decide(actor, connection.owner, action, connection.connectedByUserId)
        if (decision == Decision.AllowAsAdmin) {
            auditLogger.record(actor, action, connectionId, decision)
        }
        decision.throwIfDenied()
        return connection
    }
}
