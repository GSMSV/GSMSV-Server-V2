package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class VmDeletionPollerTest {
    private val operationService = mockk<OperationService>(relaxed = true)
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<VmResourceReader>()
    private val deletionService = mockk<VmDeletionService>(relaxed = true)
    private val sessionLock = mockk<SessionAdvisoryLock>()
    private val poller =
        VmDeletionPoller(operationService, loader, reader, deletionService, sessionLock, Clock.fixed(NOW, ZoneOffset.UTC))

    @BeforeEach
    fun setUp() {
        every { sessionLock.tryWithLock(any(), any()) } answers {
            secondArg<() -> Unit>().invoke()
            true
        }
    }

    @Test
    fun `맡기지 못한 채 1분이 지난 삭제만 이어서 맡긴다`() {
        val stale = operation("op-7w8k9q0p1a2s", NOW.minusSeconds(60))
        val inRequest = operation("op-8w8k9q0p1a2s", NOW.minusSeconds(59))
        val vm = mockk<Vm>()
        every { operationService.pendingLocal(OperationType.VM_DELETE) } returns listOf(stale, inRequest)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns vm

        poller.poll()

        verify(exactly = 1) { deletionService.handOver(any(), any()) }
        verify { deletionService.handOver(stale, vm) }
    }

    @Test
    fun `할 일이 없으면 잠금용 연결을 잡지 않는다`() {
        every { operationService.pendingLocal(OperationType.VM_DELETE) } returns emptyList()

        poller.poll()

        verify(exactly = 0) { sessionLock.tryWithLock(any(), any()) }
    }

    @Test
    fun `VM이 이미 지워졌으면 작업을 끝낸다`() {
        val stale = operation("op-7w8k9q0p1a2s", NOW.minusSeconds(120))
        every { operationService.pendingLocal(OperationType.VM_DELETE) } returns listOf(stale)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        poller.poll()

        verify { operationService.finishWithoutJob(stale.id, null) }
        verify(exactly = 0) { deletionService.handOver(any(), any()) }
    }

    @Test
    fun `하나가 실패해도 나머지를 이어서 한다`() {
        val first = operation("op-7w8k9q0p1a2s", NOW.minusSeconds(120))
        val second = operation("op-8w8k9q0p1a2s", NOW.minusSeconds(120))
        every { operationService.pendingLocal(OperationType.VM_DELETE) } returns listOf(first, second)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns mockk<Vm>()
        every { deletionService.handOver(first, any()) } throws IllegalStateException("DB 오류")

        poller.poll()

        verify { deletionService.handOver(second, any()) }
    }

    private fun operation(
        id: String,
        createdAt: Instant,
    ) = Operation(id, OperationType.VM_DELETE, GRN, Owner.User(USER_ID), USER_ID, createdAt)

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val GRN = "grn:$USER_ID:vm-k3m9x2p7q4ta"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
