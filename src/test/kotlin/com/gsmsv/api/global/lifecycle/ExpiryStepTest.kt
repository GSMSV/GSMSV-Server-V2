package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals

class ExpiryStepTest {
    @Test
    fun `만료 7일 전이 되기 전에는 아무것도 하지 않는다`() {
        assertEquals(ExpiryStep.Skip, plan(LifecycleStatus.ACTIVE, NOW.plus(days(8)), state = null))
    }

    @Test
    fun `임박 알림은 지난 단계 중 만료에 가장 가까운 것 하나만 보낸다`() {
        assertEquals(ExpiryStep.Notify(ExpiryNotice.DAYS_7), plan(LifecycleStatus.ACTIVE, NOW.plus(days(7)), state = null))
        assertEquals(ExpiryStep.Notify(ExpiryNotice.DAYS_3), plan(LifecycleStatus.ACTIVE, NOW.plus(days(2)), state = null))
        assertEquals(ExpiryStep.Notify(ExpiryNotice.DAYS_1), plan(LifecycleStatus.ACTIVE, NOW.plus(Duration.ofHours(1)), state = null))
    }

    @Test
    fun `같은 만료 시각에 보낸 단계는 다시 보내지 않고 다음 단계만 보낸다`() {
        val expiresAt = NOW.plus(days(2))
        val sentThree = state(expiresAt, ExpiryNotice.DAYS_3)
        val sentSeven = state(expiresAt, ExpiryNotice.DAYS_7)

        assertEquals(ExpiryStep.Skip, plan(LifecycleStatus.ACTIVE, expiresAt, sentThree))
        assertEquals(ExpiryStep.Notify(ExpiryNotice.DAYS_3), plan(LifecycleStatus.ACTIVE, expiresAt, sentSeven))
    }

    @Test
    fun `연장으로 만료 시각이 바뀌면 알림을 처음부터 다시 센다`() {
        val sentBeforeExtension = state(NOW.plus(days(1)), ExpiryNotice.DAYS_1)

        assertEquals(ExpiryStep.Notify(ExpiryNotice.DAYS_7), plan(LifecycleStatus.ACTIVE, NOW.plus(days(6)), sentBeforeExtension))
    }

    @Test
    fun `만료 시각이 지난 사용 중 자원은 임박 알림 없이 정지한다`() {
        assertEquals(ExpiryStep.Suspend, plan(LifecycleStatus.ACTIVE, NOW, state = null))
        assertEquals(ExpiryStep.Suspend, plan(LifecycleStatus.ACTIVE, NOW.minus(days(5)), state(NOW.minus(days(5)), ExpiryNotice.DAYS_7)))
    }

    @Test
    fun `정지 유예 중에는 멈추지 못한 자원만 다시 멈추고 만료 3일 뒤 삭제한다`() {
        val expiresAt = NOW.minus(days(1))
        val pending = state(expiresAt, ExpiryNotice.SUSPENDED).apply { beginStop(NOW) }
        val stopped = state(expiresAt, ExpiryNotice.SUSPENDED).apply { recordStop(stopped = true, requested = false, now = NOW) }

        assertEquals(ExpiryStep.RetryStop, plan(LifecycleStatus.SUSPENDED, expiresAt, pending))
        assertEquals(ExpiryStep.Skip, plan(LifecycleStatus.SUSPENDED, expiresAt, stopped))
        assertEquals(ExpiryStep.Delete, plan(LifecycleStatus.SUSPENDED, NOW.minus(days(3)), pending))
    }

    @Test
    fun `만들기에 실패한 자원은 정지 없이 만료 3일 뒤 삭제한다`() {
        assertEquals(ExpiryStep.Skip, plan(LifecycleStatus.FAILED, NOW.minus(days(2)), state = null))
        assertEquals(ExpiryStep.Delete, plan(LifecycleStatus.FAILED, NOW.minus(days(3)), state = null))
    }

    @Test
    fun `지난 삭제가 실패해 삭제 중에 남은 자원은 삭제 시각이 지났으면 다시 지운다`() {
        assertEquals(ExpiryStep.Delete, plan(LifecycleStatus.DELETING, NOW.minus(days(4)), state = null))
        assertEquals(ExpiryStep.Skip, plan(LifecycleStatus.DELETING, NOW, state = null))
    }

    @Test
    fun `만드는 중인 자원은 예정 시각이 지나도 건너뛴다`() {
        assertEquals(ExpiryStep.Skip, plan(LifecycleStatus.BUSY, NOW.minus(days(10)), state = null))
    }

    @Test
    fun `연장은 만료 7일 전부터 늦은 쪽 시각에 14일을 더한다`() {
        val expiresAt = NOW.plus(days(5))

        assertEquals(expiresAt.plus(days(14)), ResourceLifetime.extendedExpiry(NOW, expiresAt))
        assertEquals(NOW.plus(days(14)), ResourceLifetime.extendedExpiry(NOW, NOW.minus(days(2))))
    }

    @Test
    fun `만료 7일 전보다 이르면 연장할 수 있는 시각과 함께 409다`() {
        val expiresAt = NOW.plus(days(8))

        val error = assertThrows<BusinessException> { ResourceLifetime.extendedExpiry(NOW, expiresAt) }

        assertEquals(ErrorCode.EXTENSION_NOT_YET_AVAILABLE, error.errorCode)
        assertEquals(expiresAt.minus(days(7)), error.details?.get("available_from"))
    }

    private fun plan(
        status: LifecycleStatus,
        expiresAt: Instant,
        state: LifecycleState?,
    ) = ExpiryStep.plan(status, expiresAt, state, NOW)

    private fun state(
        expiresAt: Instant,
        notice: ExpiryNotice,
    ) = LifecycleState(GRN, expiresAt, NOW).apply { recordNotice(expiresAt, notice, NOW) }

    private fun days(count: Long) = Duration.ofDays(count)

    private companion object {
        const val GRN = "grn:user-a1b2c3d4e5f6:vm-k3m9x2p7q4ta"
        val NOW: Instant = Instant.parse("2026-12-07T00:00:00Z")
    }
}
