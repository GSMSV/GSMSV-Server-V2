package com.gsmsv.api.global.lifecycle

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

/**
 * 자원 하나의 수명 처리 기록. 단계 알림을 만료 시각 하나에 한 번만 보내고, Infra 정지가 실패했으면 다음 회차에 다시 보내려고 둔다.
 *
 * 알림 기록은 [expiresAt]에 묶인다. 연장으로 만료 시각이 바뀌면 처음부터 다시 센다.
 * 자원 엔티티에 칸을 두지 않고 GRN으로 묶어, 자원 종류가 늘어도 이 표 하나로 처리한다.
 */
@Entity
@Table(name = "resource_lifecycle_states")
class LifecycleState(
    @Id
    @Column(name = "resource_grn", length = 80, nullable = false)
    val resourceGrn: String,
    initialExpiresAt: Instant,
    initialUpdatedAt: Instant,
) {
    /** [notice]가 가리키는 만료 시각 */
    @Column(name = "expires_at", nullable = false)
    final var expiresAt: Instant = initialExpiresAt
        private set

    /** 마지막으로 보낸 단계 알림 */
    @Enumerated(EnumType.STRING)
    @Column(name = "notified_stage", length = 16)
    final var notice: ExpiryNotice? = null
        private set

    /** 정지 상태로 바꿨지만 Infra에서 아직 멈췄다고 확인하지 못했다 */
    @Column(name = "stop_pending", nullable = false)
    final var stopPending: Boolean = false
        private set

    /** 이번 정지에서 Infra에 멈춤을 맡긴 횟수. 처음은 정상 종료, 그다음부터는 강제 종료를 맡긴다 */
    @Column(name = "stop_attempts", nullable = false)
    final var stopAttempts: Int = 0
        private set

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialUpdatedAt
        private set

    /** 지금 만료 시각 [current]에 대해 보낸 마지막 알림. 연장돼 만료 시각이 바뀌었으면 null */
    fun noticeFor(current: Instant): ExpiryNotice? = if (expiresAt == current) notice else null

    fun recordNotice(
        current: Instant,
        sent: ExpiryNotice,
        now: Instant,
    ) {
        expiresAt = current
        notice = sent
        updatedAt = now
    }

    /** 새로 정지했다. 멈춤을 맡긴 횟수를 처음부터 센다 */
    fun beginStop(now: Instant) {
        stopPending = true
        stopAttempts = 0
        updatedAt = now
    }

    /** 멈춤을 맡긴 결과를 남긴다. [stopped]면 더 할 일이 없고, [requested]면 이번에 Infra에 맡겼다 */
    fun recordStop(
        stopped: Boolean,
        requested: Boolean,
        now: Instant,
    ) {
        stopPending = !stopped
        if (stopped) {
            stopAttempts = 0
        } else if (requested) {
            stopAttempts += 1
        }
        updatedAt = now
    }
}
