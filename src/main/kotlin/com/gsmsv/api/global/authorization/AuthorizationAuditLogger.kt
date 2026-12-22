package com.gsmsv.api.global.authorization

import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * 거부 이유. 응답은 404·403으로만 나가므로 서버 기록에서 원인을 구분한다 (22번 9장의 이유 코드 예).
 * [OWNER_MISMATCH]는 계약의 예에 없는 값으로, 요청 GRN의 소유자 칸이 DB와 다른 경우다.
 */
enum class DenialReason {
    RESOURCE_NOT_FOUND,
    OWNER_MISMATCH,
    NO_RELATION,
    ROLE_LACKS_ACTION,
    TEAM_NOT_APPROVED,
}

/**
 * 권한 감사 로그. 관리자 통과, 팀 전용 로더의 모든 판단, 서비스 자원 로더의 거부를 남긴다.
 * DB 감사 테이블에는 쓰지 않는다. request_id는 MDC 값을 로그 패턴(`logging.pattern.correlation`)이 줄 앞에 붙인다.
 */
class AuthorizationAuditLogger {
    private val log = KotlinLogging.logger(AUDIT_LOGGER_NAME)

    fun record(
        actor: Actor,
        action: Action,
        target: String,
        decision: Decision,
    ) {
        log.info { "actor=${describe(actor)} action=$action target=$target decision=$decision" }
    }

    /** 거부 한 건을 한 줄로 남긴다. [target]에는 파서를 통과한 값만 넘긴다 (로그 주입 방지) */
    fun recordDenial(
        actor: Actor,
        action: Action,
        target: String,
        decision: Decision,
        reason: DenialReason,
    ) {
        val status = if (decision == Decision.NotFound) 404 else 403
        log.info { "actor=${describe(actor)} action=$action target=$target decision=$decision status=$status reason=$reason" }
    }

    private fun describe(actor: Actor): String =
        when (actor) {
            is UserActor -> "user:${actor.userId}"
            is AdminActor -> "admin:${actor.userId}"
            SystemActor -> "system"
        }

    companion object {
        const val AUDIT_LOGGER_NAME = "audit.authorization"
    }
}
