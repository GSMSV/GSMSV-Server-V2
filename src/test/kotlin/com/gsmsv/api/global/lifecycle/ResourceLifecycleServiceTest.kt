package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceLifecycleServiceTest {
    private val states = mutableMapOf<String, LifecycleState>()
    private val stateRepository =
        mockk<LifecycleStateRepository> {
            every { findAllById(any()) } answers { firstArg<Iterable<String>>().mapNotNull { states[it] } }
            every { findById(any()) } answers { Optional.ofNullable(states[firstArg()]) }
            every { save(any()) } answers { firstArg<LifecycleState>().also { states[it.resourceGrn] = it } }
            every { delete(any()) } answers { states.remove(firstArg<LifecycleState>().resourceGrn) }
        }
    private val operationService = mockk<OperationService> { every { hasUnfinished(any(), any()) } returns false }
    private val sent = mutableListOf<NotificationMessage>()
    private val notificationSender =
        mockk<NotificationSender> { every { send(any(), any()) } answers { sent += secondArg<NotificationMessage>() } }
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val handler = FakeHandler()

    private fun service(now: Instant = NOW) =
        ResourceLifecycleService(
            listOf(handler),
            stateRepository,
            operationService,
            notificationSender,
            auditRecorder,
            mockk<PlatformTransactionManager>(relaxed = true),
            Clock.fixed(now, ZoneOffset.UTC),
        )

    @Test
    fun `임박 알림은 만료 시각 하나에 단계마다 한 번만 보낸다`() {
        handler.resource = FakeExpiring(NOW.plus(Duration.ofDays(6)))

        service().runOnce()
        service().runOnce()

        assertEquals(listOf(NotificationCategory.EXPIRY_7D), sent.map { it.category })
        assertEquals(ExpiryNotice.DAYS_7, states.getValue(GRN).notice)
        assertEquals(listOf(Action.VIEW), handler.loadedWith)
    }

    @Test
    fun `만료되면 정지하고 정지 알림과 감사 로그를 남긴 뒤 멈춤을 맡긴다`() {
        handler.resource = FakeExpiring(NOW.minus(Duration.ofMinutes(1)))
        handler.stopResult = StopResult.REQUESTED

        service().runOnce()

        assertEquals(LifecycleStatus.SUSPENDED, handler.resource.lifecycleStatus)
        assertEquals(listOf(NotificationCategory.SUSPENDED), sent.map { it.category })
        assertEquals(listOf(Action.EXPIRE_SUSPEND), handler.loadedWith)
        assertEquals(listOf(0), handler.stopAttempts)
        verify { auditRecorder.record(SystemActor, AuditEventType.EXPIRY_SUSPEND, GRN, any()) }
        val state = states.getValue(GRN)
        assertTrue(state.stopPending)
        assertEquals(1, state.stopAttempts)
    }

    @Test
    fun `멈추지 못한 자원은 다음 회차에 앞서 맡긴 횟수와 함께 다시 멈춘다`() {
        handler.resource = FakeExpiring(NOW.minus(Duration.ofMinutes(1)))
        handler.stopResult = StopResult.REQUESTED
        service().runOnce()
        handler.stopResult = StopResult.STOPPED

        service(NOW.plus(Duration.ofMinutes(1))).runOnce()
        service(NOW.plus(Duration.ofMinutes(2))).runOnce()

        assertEquals(listOf(0, 1), handler.stopAttempts)
        assertEquals(false, states.getValue(GRN).stopPending)
        assertEquals(1, sent.size)
    }

    @Test
    fun `끝나지 않은 작업이 있으면 그 회차에는 정지하지 않는다`() {
        handler.resource = FakeExpiring(NOW.minus(Duration.ofMinutes(1)))
        every { operationService.hasUnfinished(any(), any()) } returns true

        service().runOnce()

        assertEquals(LifecycleStatus.ACTIVE, handler.resource.lifecycleStatus)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `만료 3일이 지난 정지 자원은 삭제를 시작하고 기록을 지운다`() {
        val expiresAt = NOW.minus(Duration.ofDays(3))
        handler.resource = FakeExpiring(expiresAt, LifecycleStatus.SUSPENDED)
        states[GRN] = LifecycleState(GRN, expiresAt, NOW)

        service().runOnce()

        assertTrue(handler.deleted)
        assertEquals(listOf(Action.EXPIRE_DELETE), handler.loadedWith)
        assertNull(states[GRN])
    }

    @Test
    fun `고른 뒤 사용자가 연장했으면 다시 읽은 값으로 보고 정지하지 않는다`() {
        handler.resource = FakeExpiring(NOW.minus(Duration.ofMinutes(1)))
        handler.extendOnLoad = NOW.plus(Duration.ofDays(13))

        service().runOnce()

        assertEquals(LifecycleStatus.ACTIVE, handler.resource.lifecycleStatus)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `한 자원이 실패해도 예외를 밖으로 던지지 않는다`() {
        handler.resource = FakeExpiring(NOW.minus(Duration.ofMinutes(1)))
        handler.failOnSuspend = true

        service().runOnce()

        assertTrue(sent.isEmpty())
    }

    private class FakeExpiring(
        override var expiresAt: Instant,
        override var lifecycleStatus: LifecycleStatus = LifecycleStatus.ACTIVE,
    ) : ExpiringResource {
        override val id: String = "vm-k3m9x2p7q4ta"
        override val owner: Owner = Owner.User(USER_ID)
        override val name: String = "내 서버"
    }

    private class FakeHandler : ExpiringResourceHandler<FakeExpiring> {
        lateinit var resource: FakeExpiring
        var stopResult = StopResult.STOPPED
        var extendOnLoad: Instant? = null
        var failOnSuspend = false
        var deleted = false
        val loadedWith = mutableListOf<Action>()
        val stopAttempts = mutableListOf<Int>()

        override val label: String = "VM"

        override fun findDue(dueBefore: Instant): List<FakeExpiring> = listOf(resource).filter { !it.expiresAt.isAfter(dueBefore) }

        override fun load(
            grn: String,
            action: Action,
        ): FakeExpiring {
            loadedWith += action
            extendOnLoad?.let { resource.expiresAt = it }
            return resource
        }

        override fun suspend(resource: FakeExpiring) {
            check(!failOnSuspend) { "정지 실패" }
            resource.lifecycleStatus = LifecycleStatus.SUSPENDED
        }

        override fun stop(
            resource: FakeExpiring,
            attempt: Int,
        ): StopResult {
            stopAttempts += attempt
            return stopResult
        }

        override fun delete(resource: FakeExpiring) {
            deleted = true
        }
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val GRN = "grn:$USER_ID:vm-k3m9x2p7q4ta"
        val NOW: Instant = Instant.parse("2026-12-07T00:00:00Z")
    }
}
