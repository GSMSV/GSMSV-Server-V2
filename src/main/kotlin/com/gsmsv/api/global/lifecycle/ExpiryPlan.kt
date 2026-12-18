package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.notification.domain.NotificationCategory
import java.time.Duration
import java.time.Instant

/**
 * 한 번만 보내는 단계 알림. 선언 순서가 단계 순서다 (뒤로 갈수록 만료에 가깝다).
 *
 * @param before 만료 시각보다 이만큼 앞선 때 보낸다. 정지 알림은 정지할 때 보내므로 null이다
 */
enum class ExpiryNotice(
    val before: Duration?,
    val category: NotificationCategory,
) {
    DAYS_7(Duration.ofDays(7), NotificationCategory.EXPIRY_7D),
    DAYS_3(Duration.ofDays(3), NotificationCategory.EXPIRY_3D),
    DAYS_1(Duration.ofDays(1), NotificationCategory.EXPIRY_1D),
    SUSPENDED(null, NotificationCategory.SUSPENDED),
    ;

    companion object {
        /** [now]에 지난 임박 알림 중 만료에 가장 가까운 것. 아직 7일 전이 안 됐거나 이미 만료됐으면 null */
        fun latestBefore(
            now: Instant,
            expiresAt: Instant,
        ): ExpiryNotice? {
            if (!now.isBefore(expiresAt)) return null
            return entries.lastOrNull { notice -> notice.before != null && !now.isBefore(expiresAt.minus(notice.before)) }
        }
    }
}

/** 한 회차에 자원 하나에 할 일 */
sealed interface ExpiryStep {
    data class Notify(
        val notice: ExpiryNotice,
    ) : ExpiryStep

    data object Suspend : ExpiryStep

    /** 정지 상태로 바꿨지만 Infra에서 아직 멈추지 못했다 */
    data object RetryStop : ExpiryStep

    data object Delete : ExpiryStep

    data object Skip : ExpiryStep

    companion object {
        /**
         * 지금 상태와 지난 기록으로 할 일을 고른다. 시각이 여러 단계를 지났으면 가장 가까운 단계 하나만 한다.
         *
         * @param state 이 자원의 수명 처리 기록. 기록의 만료 시각이 지금 만료 시각과 다르면(연장됨) 알림을 처음부터 다시 센다
         */
        fun plan(
            status: LifecycleStatus,
            expiresAt: Instant,
            state: LifecycleState?,
            now: Instant,
        ): ExpiryStep {
            val deleteDue = !now.isBefore(ResourceLifetime.deleteAt(expiresAt))
            return when (status) {
                LifecycleStatus.ACTIVE -> {
                    if (!now.isBefore(expiresAt)) return Suspend
                    val due = ExpiryNotice.latestBefore(now, expiresAt) ?: return Skip
                    val sent = state?.noticeFor(expiresAt)
                    if (sent == null || sent < due) Notify(due) else Skip
                }

                LifecycleStatus.SUSPENDED -> {
                    when {
                        deleteDue -> Delete
                        state?.stopPending == true -> RetryStop
                        else -> Skip
                    }
                }

                LifecycleStatus.FAILED, LifecycleStatus.DELETING -> {
                    if (deleteDue) Delete else Skip
                }

                LifecycleStatus.BUSY -> {
                    Skip
                }
            }
        }
    }
}
