package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.InfraVmPowerAction
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPowerAction
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals

class VmPowerServiceTest {
    private val operationGuard = mockk<VmOperationGuard>(relaxed = true)
    private val operationService = mockk<OperationService>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val service = VmPowerService(operationGuard, operationService, infraClient, auditRecorder)
    private val actor = UserActor(USER_ID)

    @Test
    fun `검사를 통과하면 operation id를 멱등 키로 전원 작업을 맡기고 작업을 붙인다`() {
        val vm = readyVm()
        every { operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { operationService.register(OperationType.VM_POWER, vm, USER_ID) } returns operation(vm)
        every { infraClient.powerVm(vm.id, InfraVmPowerAction.SHUTDOWN, OPERATION_ID) } returns InfraJobAccepted("job-1", "queued", 0)

        val response = service.power(actor, vm, VmPowerAction.SHUTDOWN)

        assertEquals("vm.power", response.operation.type)
        assertEquals("active", response.resource.status)
        verifyOrder {
            // 같은 VM의 작업 접수를 잠근 뒤에 끝나지 않은 작업을 본다
            operationGuard.lock(vm)
            operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)
            operationService.register(OperationType.VM_POWER, vm, USER_ID)
            auditRecorder.record(actor, AuditEventType.VM_POWER, "grn:$USER_ID:${vm.id}", any())
            infraClient.powerVm(vm.id, InfraVmPowerAction.SHUTDOWN, OPERATION_ID)
            operationService.attachJob(OPERATION_ID, "job-1")
        }
    }

    @Test
    fun `만드는 중이면 끝나지 않은 작업보다 먼저 VM_NOT_READY다`() {
        val vm = newVm()
        every { operationService.hasUnfinished(any(), any()) } returns true

        assertEquals(ErrorCode.VM_NOT_READY, assertThrows<BusinessException> { service.power(actor, vm, VmPowerAction.START) }.errorCode)
    }

    @Test
    fun `끝나지 않은 작업이 있으면 만료보다 먼저 OPERATION_IN_PROGRESS다`() {
        val vm = readyVm().apply { suspend() }
        every { operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS) } returns true

        val error = assertThrows<BusinessException> { service.power(actor, vm, VmPowerAction.START) }

        assertEquals(ErrorCode.OPERATION_IN_PROGRESS, error.errorCode)
    }

    @Test
    fun `만료된 VM은 켜기·재시작을, 초기 설정 중인 VM은 끄기를 막고 Infra를 부르지 않는다`() {
        every { operationService.hasUnfinished(any(), any()) } returns false
        val suspended = readyVm().apply { suspend() }
        val initializing = newVm().apply { markActive("192.0.2.5") }

        assertEquals(
            ErrorCode.VM_EXPIRED,
            assertThrows<BusinessException> { service.power(actor, suspended, VmPowerAction.REBOOT) }.errorCode,
        )
        assertEquals(
            ErrorCode.VM_INITIALIZING,
            assertThrows<BusinessException> { service.power(actor, initializing, VmPowerAction.STOP) }.errorCode,
        )
        verify(exactly = 0) { operationService.register(any(), any(), any()) }
        verify(exactly = 0) { infraClient.powerVm(any(), any(), any()) }
    }

    @Test
    fun `삭제 중인 VM은 409 CONFLICT다`() {
        val vm = readyVm().apply { startDeleting() }

        assertEquals(ErrorCode.CONFLICT, assertThrows<BusinessException> { service.power(actor, vm, VmPowerAction.STOP) }.errorCode)
    }

    private fun readyVm() = newVm().apply { markActive("192.0.2.5") }.apply { markInitialized() }

    private fun operation(vm: Vm) = Operation(OPERATION_ID, OperationType.VM_POWER, "grn:${vm.owner.id}:${vm.id}", vm.owner, USER_ID, NOW)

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
        )

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
