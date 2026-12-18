package com.gsmsv.api.audit.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.domain.AuditLog
import com.gsmsv.api.audit.dto.AuditLogResponse
import com.gsmsv.api.audit.repository.AuditLogRepository
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 감사 로그 목록의 거르기 조건. null이면 그 조건으로 거르지 않는다 */
data class AuditLogFilter(
    val eventType: AuditEventType? = null,
    val actorId: String? = null,
    val target: String? = null,
)

/**
 * 관리자 감사 로그 목록 (11.18). 최신순 커서 페이지로 준다.
 *
 * 관리자 판단은 controller가 [com.gsmsv.api.global.authorization.PlatformLoader]로 끝낸다.
 */
@Service
class AuditLogQueryService(
    private val auditLogRepository: AuditLogRepository,
) {
    @Transactional(readOnly = true)
    fun list(
        filter: AuditLogFilter,
        page: CursorPageRequest,
    ): CursorPage<AuditLogResponse> {
        val cursor = page.decodedCursor()
        // 이 목록의 커서 id는 숫자다. 다른 목록이 준 커서를 보내면 형식 오류로 본다
        val cursorId = cursor?.let { it.id.toLongOrNull() ?: throw BusinessException(ErrorCode.INVALID_CURSOR) }
        val rows =
            auditLogRepository.findPage(
                eventType = filter.eventType,
                actorId = filter.actorId,
                target = filter.target,
                cursorCreatedAt = cursor?.createdAt,
                cursorId = cursorId,
                pageable = PageRequest.of(0, page.limit + 1),
            )
        return CursorPage.of(rows, page.limit, ::cursorOf, AuditLogResponse::from)
    }

    private fun cursorOf(log: AuditLog) = Cursor(log.createdAt, checkNotNull(log.id).toString())
}
