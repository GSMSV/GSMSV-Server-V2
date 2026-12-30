package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.infra.network.PortSyncResult
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals

class VmDeletionServiceTest {
    private val vmRepository = mockk<VmRepository> { every { saveAndFlush(any<Vm>()) } answers { firstArg() } }
    private val operationGuard = mockk<VmOperationGuard>(relaxed = true)
    private val operationService = mockk<OperationService>(relaxed = true)
    private val networkClient = mockk<NetworkInfraClient>()
    private val domainService = mockk<DomainService>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val service =
        VmDeletionService(vmRepository, operationGuard, operationService, networkClient, domainService, infraClient, auditRecorder)
    private val actor = UserActor(USER_ID)

    @BeforeEach
    fun setUp() {
        every { operationService.hasUnfinished(any(), VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { operationService.register(OperationType.VM_DELETE, any(), USER_ID) } answers {
            val vm = secondArg<Vm>()
            Operation(OPERATION_ID, OperationType.VM_DELETE, "grn:${vm.owner.id}:${vm.id}", vm.owner, USER_ID, NOW)
        }
        every { networkClient.syncVmPorts(any(), any(), any()) } returns PortSyncResult(applied = true)
    }

    @Test
    fun `포트와 라우트를 회수한 뒤 VM 지우기를 맡기고 deleting으로 답한다`() {
        val vm = activeVm()
        every { infraClient.deleteVm(vm.id, OPERATION_ID) } returns InfraJobAccepted("job-1", "queued", 0)

        val response = service.beginDeletion(actor, vm, ENCODED_NAME)

        assertEquals(VmStatus.DELETING, vm.status)
        assertEquals("deleting", response.resource.status)
        verifyOrder {
            operationGuard.lock(vm)
            operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)
            vmRepository.saveAndFlush(vm)
            operationService.register(OperationType.VM_DELETE, vm, USER_ID)
            auditRecorder.record(actor, AuditEventType.VM_DELETE, "grn:$USER_ID:${vm.id}", any())
            networkClient.syncVmPorts(vm.id, VM_IP, emptyList())
            domainService.resyncRoutes()
            infraClient.deleteVm(vm.id, OPERATION_ID)
            operationService.attachJob(OPERATION_ID, "job-1")
        }
    }

    @Test
    fun `Infra에 VM이 이미 없으면 작업 없이 성공으로 끝낸다`() {
        val vm = activeVm()
        every { infraClient.deleteVm(vm.id, OPERATION_ID) } returns null

        service.beginDeletion(actor, vm, ENCODED_NAME)

        verify { operationService.finishWithoutJob(OPERATION_ID, null) }
        verify(exactly = 0) { operationService.attachJob(any(), any()) }
    }

    @Test
    fun `회수가 실패하면 VM 지우기를 맡기지 않고 작업을 실패로 남기며 VM은 deleting에 둔다`() {
        val vm = activeVm()
        every { domainService.resyncRoutes() } throws BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)

        val response = service.beginDeletion(actor, vm, ENCODED_NAME)

        assertEquals("deleting", response.resource.status)
        assertEquals(VmStatus.DELETING, vm.status)
        verify { operationService.finishWithoutJob(OPERATION_ID, match { it.retryable }) }
        verify(exactly = 0) { infraClient.deleteVm(any(), any()) }
    }

    @Test
    fun `지난 삭제가 실패해 deleting에 남은 VM은 다시 지울 수 있다`() {
        val vm = activeVm().apply { startDeleting() }
        every { infraClient.deleteVm(vm.id, OPERATION_ID) } returns InfraJobAccepted("job-2", "queued", 0)

        service.beginDeletion(actor, vm, ENCODED_NAME)

        verify { operationService.attachJob(OPERATION_ID, "job-2") }
    }

    @Test
    fun `확인 헤더가 없거나 다르면 상태를 바꾸지 않고 400이다`() {
        val vm = activeVm()

        val missing = assertThrows<BusinessException> { service.beginDeletion(actor, vm, null) }
        val mismatch = assertThrows<BusinessException> { service.beginDeletion(actor, vm, "other") }

        assertEquals(ErrorCode.VALIDATION_FAILED, missing.errorCode)
        assertEquals(ErrorCode.CONFIRMATION_MISMATCH, mismatch.errorCode)
        assertEquals(VmStatus.ACTIVE, vm.status)
        verify(exactly = 0) { operationService.register(any(), any(), any()) }
    }

    @Test
    fun `만드는 중이면 VM_NOT_READY, 끝나지 않은 작업이 있으면 OPERATION_IN_PROGRESS다`() {
        val creating = newVm()
        val busy = activeVm()
        every { operationService.hasUnfinished(busy, VmRules.EXCLUSIVE_OPERATIONS) } returns true

        assertEquals(
            ErrorCode.VM_NOT_READY,
            assertThrows<BusinessException> { service.beginDeletion(actor, creating, ENCODED_NAME) }.errorCode,
        )
        assertEquals(
            ErrorCode.OPERATION_IN_PROGRESS,
            assertThrows<BusinessException> { service.beginDeletion(actor, busy, ENCODED_NAME) }.errorCode,
        )
        assertEquals(VmStatus.ACTIVE, busy.status)
    }

    private fun activeVm() = newVm().apply { markActive() }

    private fun newVm() =
        Vm.create(
            id = "vm-k3m9x2p7q4ta",
            name = "내 서버",
            purpose = "개발",
            owner = Owner.User(USER_ID),
            image = "ubuntu-24.04",
            vcpu = 2,
            ramGb = 4,
            ssdGb = 20,
            initialUsername = "ubuntu",
            initialPasswordEncrypted = "encrypted",
            createdBy = USER_ID,
            expiresAt = NOW,
            placement = VmPlacement("node-1", 120, VM_IP),
        )

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val VM_IP = "192.0.2.5"

        // "내 서버"를 퍼센트 인코딩한 값
        const val ENCODED_NAME = "%EB%82%B4%20%EC%84%9C%EB%B2%84"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
