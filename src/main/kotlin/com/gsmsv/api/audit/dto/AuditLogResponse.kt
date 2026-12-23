package com.gsmsv.api.audit.dto

import com.gsmsv.api.audit.domain.AuditLog
import java.time.Instant

/** 감사 로그 목록(11.18)의 한 항목. 계약 audit 명세의 `AuditLog` */
data class AuditLogResponse(
    val id: String,
    val requestId: String?,
    val actorType: String,
    val actorId: String?,
    val eventType: String,
    val target: String,
    val details: Map<String, String>,
    val createdAt: Instant,
) {
    companion object {
        fun from(log: AuditLog) =
            AuditLogResponse(
                id = checkNotNull(log.id) { "저장되지 않은 감사 로그입니다." }.toString(),
                requestId = log.requestId,
                actorType = log.actorType.name.lowercase(),
                actorId = log.actorId,
                eventType = log.eventType.value,
                target = log.target,
                details = log.details,
                createdAt = log.createdAt,
            )
    }
}
