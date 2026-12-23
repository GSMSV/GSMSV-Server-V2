package com.gsmsv.api.audit.repository

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.domain.AuditLog
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface AuditLogRepository : JpaRepository<AuditLog, Long> {
    /**
     * 거르기 조건이 null이면 그 조건을 보지 않는다. `created_at`·`id` 내림차순이라 `idx_audit_logs_created`를 탄다.
     * 커서 시각은 null이면 PostgreSQL이 타입을 알 수 없어(`could not determine data type`) cast로 알려 준다
     */
    @Query(
        """
        select log from AuditLog log
        where (:eventType is null or log.eventType = :eventType)
          and (:actorId is null or log.actorId = :actorId)
          and (:target is null or log.target = :target)
          and (cast(:cursorCreatedAt as Instant) is null
            or log.createdAt < :cursorCreatedAt
            or (log.createdAt = :cursorCreatedAt and log.id < :cursorId))
        order by log.createdAt desc, log.id desc
        """,
    )
    fun findPage(
        @Param("eventType") eventType: AuditEventType?,
        @Param("actorId") actorId: String?,
        @Param("target") target: String?,
        @Param("cursorCreatedAt") cursorCreatedAt: Instant?,
        @Param("cursorId") cursorId: Long?,
        pageable: Pageable,
    ): List<AuditLog>
}
