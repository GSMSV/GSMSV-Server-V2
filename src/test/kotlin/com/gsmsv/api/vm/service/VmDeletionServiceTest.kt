package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.PortForwardService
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
    private val portForwardService = mockk<PortForwardService>(relaxed = true)
    private val domainService = mockk<DomainService>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val starter = VmDeletionStarter(vmRepository, operationGuard, operationService, auditRecorder)
    private val service = VmDeletionService(starter, operationService, portForwardService, domainService, infraClient)
    private val actor = UserActor(USER_ID)

    @BeforeEach
    fun setUp() {
        every { operationService.hasUnfinished(any(), VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { operationService.register(OperationType.VM_DELETE, any(), any()) } answers { operation(secondArg(), thirdArg()) }
        every { operationService.current(OPERATION_ID) } answers { operation(activeVm(), USER_ID) }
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
            portForwardService.reclaimAllOf(vm)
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

    @Test
    fun `예상하지 못한 오류로 맡기지 못해도 이미 커밋한 작업을 실패로 끝낸다`() {
        val vm = activeVm()
        every { infraClient.deleteVm(vm.id, OPERATION_ID) } throws IllegalStateException("응답 해석 실패")

        val response = service.beginDeletion(actor, vm, ENCODED_NAME)

        assertEquals("deleting", response.resource.status)
        verify { operationService.finishWithoutJob(OPERATION_ID, match { it.retryable }) }
    }

    @Test
    fun `맡긴 결과를 적지 못하면 실패로 끝내지 않고 폴러가 이어서 하도록 남긴 채 접수로 답한다`() {
        val vm = activeVm()
        every { infraClient.deleteVm(vm.id, OPERATION_ID) } returns InfraJobAccepted("job-1", "queued", 0)
        every { operationService.attachJob(OPERATION_ID, "job-1") } throws IllegalStateException("DB 오류")

        val response = service.beginDeletion(actor, vm, ENCODED_NAME)

        assertEquals(OPERATION_ID, response.operation.id)
        assertEquals("queued", response.operation.status)
        verify(exactly = 0) { operationService.finishWithoutJob(any(), any()) }
    }

    @Test
    fun `만료 삭제와 팀 해체 삭제는 시작만 하고 Infra를 부르지 않는다`() {
        val expired = activeVm()
        val dissolved = activeVm()

        service.beginExpiryDeletion(expired)
        val operation = service.scheduleDeletion(actor, dissolved)

        assertEquals(OPERATION_ID, operation.id)
        assertEquals(listOf(VmStatus.DELETING, VmStatus.DELETING), listOf(expired.status, dissolved.status))
        verify { operationService.register(OperationType.VM_DELETE, expired, SYSTEM_OPERATION_CREATOR) }
        verify { auditRecorder.record(SystemActor, AuditEventType.VM_DELETE, any(), any()) }
        verify(exactly = 0) { portForwardService.reclaimAllOf(any()) }
        verify(exactly = 0) { domainService.resyncRoutes() }
        verify(exactly = 0) { infraClient.deleteVm(any(), any()) }
    }

    private fun operation(
        vm: Vm,
        createdBy: String,
    ) = Operation(OPERATION_ID, OperationType.VM_DELETE, "grn:${vm.owner.id}:${vm.id}", vm.owner, createdBy, NOW)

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
