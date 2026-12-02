package com.gsmsv.api.audit.controller

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.dto.AuditLogResponse
import com.gsmsv.api.audit.service.AuditLogFilter
import com.gsmsv.api.audit.service.AuditLogQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.PlatformLoader
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/admin/audit-logs")
class AdminAuditLogController(
    private val platformLoader: PlatformLoader,
    private val auditLogQueryService: AuditLogQueryService,
) {
    /** 관리자 감사 로그 목록 (11.18). 관리자가 아니면 403 `ACCESS_DENIED` */
    @RequirePermission(Action.VIEW_AUDIT_LOG)
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @RequestParam("event_type", required = false) eventType: String?,
        @RequestParam(required = false) actor: String?,
        @RequestParam(required = false) target: String?,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<AuditLogResponse> {
        platformLoader.authorize(user.toActor(), Action.VIEW_AUDIT_LOG)
        val filter =
            AuditLogFilter(
                eventType = eventType?.let(::parseEventType),
                actorId = actor?.let(IdParser::requireUserId),
                target = target?.also(::verifyTarget),
            )
        return auditLogQueryService.list(filter, page)
    }

    /** @throws BusinessException 목록에 없는 이름이면 400 `VALIDATION_FAILED` */
    private fun parseEventType(value: String): AuditEventType =
        AuditEventType.fromValue(value)
            ?: throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("event_type", "감사 대상 동작 이름이 아닙니다."))),
            )

    /**
     * 대상은 기록과 정확히 같은 값으로만 거르지만, 형식은 파서로 먼저 검사한다.
     * GRN은 자르지 않고, 하위 자원 표기인지만 보고 맞는 파서에 통째로 넘긴다.
     *
     * @throws BusinessException GRN·하위 자원 표기가 틀리면 400 `INVALID_GRN`, 사용자·팀 id가 틀리면 400 `INVALID_RESOURCE_ID`
     */
    private fun verifyTarget(target: String) {
        when {
            !target.startsWith(GRN_SCHEME) -> verifyMemberId(target)
            SUB_RESOURCE_SEPARATOR in target -> GrnParser.parseSubResource(target)
            else -> GrnParser.parse(target)
        }
    }

    private fun verifyMemberId(id: String) {
        if (id.startsWith(USER_PREFIX)) IdParser.requireUserId(id) else IdParser.requireTeamId(id)
    }

    private companion object {
        const val GRN_SCHEME = "grn:"
        const val SUB_RESOURCE_SEPARATOR = '/'
        const val USER_PREFIX = "user-"
    }
}
