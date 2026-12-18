package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.lifecycle.StopResult
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.InfraVmPowerAction
import com.gsmsv.api.infra.vm.InfraVmState
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.infra.vm.VmPower
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals

class VmExpiryHandlerTest {
    private val vmRepository = mockk<VmRepository> { every { saveAndFlush(any<Vm>()) } answers { firstArg() } }
    private val operationGuard = mockk<VmOperationGuard>(relaxed = true)
    private val operationService = mockk<OperationService>(relaxed = true)
    private val deletionService = mockk<VmDeletionService>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val handler =
        VmExpiryHandler(
            vmRepository,
            mockk<ServiceResourceLoader>(),
            mockk<VmResourceReader>(),
            operationGuard,
            operationService,
            deletionService,
            infraClient,
            auditRecorder,
        )

    @Test
    fun `정지는 같은 VM의 작업 접수를 잠근 뒤 상태만 바꾼다`() {
        val vm = activeVm()

        handler.suspend(vm)

        assertEquals(VmStatus.SUSPENDED, vm.status)
        verifyOrder {
            operationGuard.lock(vm)
            vmRepository.saveAndFlush(vm)
        }
    }

    @Test
    fun `처음에는 정상 종료를, 그다음부터는 강제 종료를 시스템 작업으로 맡긴다`() {
        val vm = activeVm().apply { suspend() }
        every { operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { infraClient.getVm(vm.id) } returns state(VmPower.RUNNING)
        every { operationService.register(OperationType.VM_POWER, vm, SYSTEM_OPERATION_CREATOR) } returns operation(vm)
        every { infraClient.powerVm(vm.id, any(), OPERATION_ID) } returns InfraJobAccepted("job-1", "queued", 0)

        assertEquals(StopResult.REQUESTED, handler.stop(vm, attempt = 0))
        assertEquals(StopResult.REQUESTED, handler.stop(vm, attempt = 1))

        verifyOrder {
            infraClient.powerVm(vm.id, InfraVmPowerAction.SHUTDOWN, OPERATION_ID)
            infraClient.powerVm(vm.id, InfraVmPowerAction.STOP, OPERATION_ID)
        }
        verify { auditRecorder.record(SystemActor, AuditEventType.VM_POWER, "grn:$USER_ID:${vm.id}", any()) }
        verify { operationService.attachJob(OPERATION_ID, "job-1") }
    }

    @Test
    fun `꺼져 있거나 가상화 서버에 없으면 멈춘 것으로 본다`() {
        val vm = activeVm().apply { suspend() }
        every { operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { infraClient.getVm(vm.id) } returnsMany listOf(state(VmPower.STOPPED), null)

        assertEquals(StopResult.STOPPED, handler.stop(vm, attempt = 1))
        assertEquals(StopResult.STOPPED, handler.stop(vm, attempt = 1))
        verify(exactly = 0) { infraClient.powerVm(any(), any(), any()) }
    }

    @Test
    fun `전원 작업을 맡기지 못하면 작업을 실패로 끝내고 다음 회차에 다시 한다`() {
        val vm = activeVm().apply { suspend() }
        every { operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { infraClient.getVm(vm.id) } returns state(VmPower.RUNNING)
        every { operationService.register(OperationType.VM_POWER, vm, SYSTEM_OPERATION_CREATOR) } returns operation(vm)
        every { infraClient.powerVm(vm.id, any(), OPERATION_ID) } throws IllegalStateException("Infra 오류")

        assertEquals(StopResult.RETRY, handler.stop(vm, attempt = 0))
        verify { operationService.finishWithoutJob(OPERATION_ID, any()) }
    }

    @Test
    fun `전원 상태를 읽지 못하거나 끝나지 않은 작업이 있으면 다음 회차에 다시 본다`() {
        val vm = activeVm().apply { suspend() }
        every { operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS) } returnsMany listOf(true, false)
        every { infraClient.getVm(vm.id) } throws IllegalStateException("Infra 오류")

        assertEquals(StopResult.RETRY, handler.stop(vm, attempt = 0))
        assertEquals(StopResult.RETRY, handler.stop(vm, attempt = 0))
        verify(exactly = 0) { operationService.register(any(), any<Vm>(), any()) }
    }

    @Test
    fun `삭제는 확인 헤더 없는 만료 삭제로 맡긴다`() {
        val vm = activeVm().apply { suspend() }

        handler.delete(vm)

        verify { deletionService.beginExpiryDeletion(vm) }
    }

    private fun state(power: VmPower) =
        InfraVmState(
            id = "vm-k3m9x2p7q4ta",
            node = "node-1",
            vmid = 100,
            power = power,
            vcpu = 2,
            memoryMb = 4096,
            ssdGb = 20,
            lock = null,
            provisioned = true,
            observedAt = NOW,
        )

    private fun operation(vm: Vm) =
        Operation(OPERATION_ID, OperationType.VM_POWER, "grn:${vm.owner.id}:${vm.id}", vm.owner, SYSTEM_OPERATION_CREATOR, NOW)

    private fun activeVm() =
        Vm
            .create(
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
            ).apply { markActive("192.0.2.5") }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
