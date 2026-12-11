package com.gsmsv.api.global.grn

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode

/**
 * GRN이 아닌 id(사용자·팀·하위 자원)의 형식 검사.
 *
 * 로더는 DB를 조회하기 전에 이 검사를 먼저 한다. 형식 오류는 존재 여부를 드러내지 않으므로 400으로 거절해도 안전하다.
 */
object IdParser {
    private val USER_ID = Regex("^${IdPattern.USER_PREFIX}-${IdPattern.LONG}$")
    private val TEAM_ID = Regex("^${IdPattern.TEAM_PREFIX}-${IdPattern.LONG}$")
    private val NOTIFICATION_ID = Regex("^${IdPattern.NOTIFICATION_PREFIX}-${IdPattern.SHORT}$")
    private val INVITATION_ID = Regex("^inv-${IdPattern.LONG}$")
    private val TEAM_MEMBER_ID = Regex("^${IdPattern.TEAM_MEMBER_PREFIX}-${IdPattern.LONG}$")
    private val OPERATION_ID = Regex("^${IdPattern.OPERATION_PREFIX}-${IdPattern.LONG}$")
    private val GITHUB_CONNECTION_ID = Regex("^${IdPattern.GITHUB_CONNECTION_PREFIX}-${IdPattern.LONG}$")
    private val SUB_RESOURCE_ID = Regex("^(${IdPattern.SUB_RESOURCE_PREFIXES})-${IdPattern.SHORT}$")
    private val SERVICE_RESOURCE_IDS = ResourceType.entries.associateWith { Regex("^${it.prefix}-${IdPattern.LONG}$") }

    /**
     * [id]가 [type] 서비스 자원 id(`{접두사}-` + 12자)의 형식인지만 본다. 요청 값 검사가 아니라,
     * Proxmox VM 이름처럼 id일 수도 아닐 수도 있는 값을 가를 때 쓴다 (관리자 노드별 VM 목록 11.15)
     */
    fun isServiceResourceId(
        id: String,
        type: ResourceType,
    ): Boolean = SERVICE_RESOURCE_IDS.getValue(type).matches(id)

    /** @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun requireUserId(id: String): String = id.also { if (!USER_ID.matches(it)) throw invalid() }

    /** @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun requireTeamId(id: String): String = id.also { if (!TEAM_ID.matches(it)) throw invalid() }

    fun requireInvitationId(id: String): String = id.also { if (!INVITATION_ID.matches(it)) throw invalid() }

    /** 멤버십 id(`mbr-` + 12자). @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun requireTeamMemberId(id: String): String = id.also { if (!TEAM_MEMBER_ID.matches(it)) throw invalid() }

    /** 알림 id(`ntf-` + 8자). @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun requireNotificationId(id: String): String = id.also { if (!NOTIFICATION_ID.matches(it)) throw invalid() }

    /** operation id(`op-` + 12자). @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun requireOperationId(id: String): String = id.also { if (!OPERATION_ID.matches(it)) throw invalid() }

    /** GitHub 연결 id(`ghc-` + 12자). @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun requireGithubConnectionId(id: String): String = id.also { if (!GITHUB_CONNECTION_ID.matches(it)) throw invalid() }

    /** @throws BusinessException 형식이 맞지 않으면 [ErrorCode.INVALID_RESOURCE_ID] */
    fun parseSubResourceId(id: String): SubResourceId {
        val match = SUB_RESOURCE_ID.matchEntire(id) ?: throw invalid()
        val type = SubResourceType.fromPrefix(match.groupValues[1]) ?: throw invalid()
        return SubResourceId(type, id)
    }

    /**
     * 하위 자원 id를 검사하고, 종류가 [expected]와 같을 때만 돌려준다.
     *
     * @throws BusinessException 형식 오류는 [ErrorCode.INVALID_RESOURCE_ID], 종류가 다르면 [ErrorCode.GRN_RESOURCE_TYPE_MISMATCH]
     */
    fun parseSubResourceId(
        id: String,
        expected: SubResourceType,
    ): SubResourceId {
        val subResourceId = parseSubResourceId(id)
        if (subResourceId.type != expected) {
            throw BusinessException(ErrorCode.GRN_RESOURCE_TYPE_MISMATCH)
        }
        return subResourceId
    }

    private fun invalid() = BusinessException(ErrorCode.INVALID_RESOURCE_ID)
}
