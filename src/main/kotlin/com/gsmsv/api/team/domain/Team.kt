package com.gsmsv.api.team.domain

import com.gsmsv.api.global.authorization.TeamResource
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "teams")
class Team(
    @Id
    @Column(length = 17, nullable = false)
    override val id: String,
    initialName: String,
    initialStatus: TeamStatus = TeamStatus.PENDING,
    initialRejectionReason: String? = null,
    initialCreatedAt: Instant = Instant.now(),
    initialUpdatedAt: Instant = initialCreatedAt,
) : TeamResource {
    @Column(nullable = false)
    final var name: String = initialName
        private set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    final var status: TeamStatus = initialStatus
        private set

    @Column(name = "rejection_reason")
    final var rejectionReason: String? = initialRejectionReason
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialUpdatedAt
        private set

    override val approved: Boolean
        get() = status == TeamStatus.APPROVED

    fun rename(name: String) {
        this.name = name
    }

    fun approve() {
        check(status == TeamStatus.PENDING) { "승인 대기 중인 팀만 승인할 수 있습니다." }
        status = TeamStatus.APPROVED
        rejectionReason = null
    }

    fun reject(reason: String) {
        check(status == TeamStatus.PENDING) { "승인 대기 중인 팀만 거절할 수 있습니다." }
        require(reason.isNotBlank()) { "거절 사유는 비어 있을 수 없습니다." }
        status = TeamStatus.REJECTED
        rejectionReason = reason
    }

    fun resubmit(name: String? = null) {
        check(status == TeamStatus.REJECTED) { "거절된 팀만 다시 신청할 수 있습니다." }
        name?.let { this.name = it }
        status = TeamStatus.PENDING
    }

    val acceptsInvitations: Boolean
        get() = status == TeamStatus.PENDING || status == TeamStatus.APPROVED

    val dissolutionRequestable: Boolean
        get() = status == TeamStatus.APPROVED || status == TeamStatus.REJECTED

    fun requestDissolution() {
        check(dissolutionRequestable) { "승인되었거나 거절된 팀만 해체를 요청할 수 있습니다." }
        status = TeamStatus.DISSOLUTION_REQUESTED
    }

    fun startDissolution() {
        check(status == TeamStatus.DISSOLUTION_REQUESTED) { "해체 요청 중인 팀만 승인할 수 있습니다." }
        status = TeamStatus.DISSOLVING
    }

    fun completeDissolution() {
        check(status == TeamStatus.DISSOLVING) { "해체 중인 팀만 완료할 수 있습니다." }
        status = TeamStatus.DISSOLVED
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }
}
