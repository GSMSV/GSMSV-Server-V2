package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.config.QuotaProperties
import com.gsmsv.api.global.config.ResourceQuota
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.InfraVmResizeRequest
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.dto.ResizeVmRequest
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

class VmResizeServiceTest {
    private val vmRepository = mockk<VmRepository> { every { saveAndFlush(any<Vm>()) } answers { firstArg() } }
    private val operationGuard = mockk<VmOperationGuard>(relaxed = true)
    private val createLock = mockk<AdvisoryLock>(relaxed = true)
    private val imageService = mockk<VmImageService>()
    private val vmService = mockk<VmService>()
    private val placementService = mockk<VmPlacementService>(relaxed = true)
    private val operationService = mockk<OperationService>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val service =
        VmResizeService(
            vmRepository,
            operationGuard,
            createLock,
            imageService,
            VmQuotaGuard(vmService, QuotaProperties(personal = ResourceQuota(4, 8, 30), team = ResourceQuota(8, 16, 60))),
            placementService,
            operationService,
            infraClient,
            auditRecorder,
        )
    private val actor = UserActor(USER_ID)

    @BeforeEach
    fun setUp() {
        every { imageService.find("ubuntu-24.04") } returns VmImage("ubuntu-24.04", "Ubuntu 24.04 LTS", 1, 1, 4)
        every { operationService.hasUnfinished(any(), VmRules.EXCLUSIVE_OPERATIONS) } returns false
        every { operationService.register(OperationType.VM_RESIZE, any(), USER_ID) } answers {
            val vm = secondArg<Vm>()
            Operation(OPERATION_ID, OperationType.VM_RESIZE, "grn:${vm.owner.id}:${vm.id}", vm.owner, USER_ID, NOW)
        }
        every { infraClient.resizeVm(any(), any(), OPERATION_ID) } returns InfraJobAccepted("job-1", "queued", 0)
    }

    @Test
    fun `늘어나는 양만 한도·노드 자리를 검사하고 목표 값을 접수한 뒤 바뀌는 칸만 Infra에 보낸다`() {
        val vm = activeVm()
        // 지금 쓰는 양에는 이 VM의 2·4·20이 들어 있다
        every { vmService.personalUsage(USER_ID) } returns VmUsage(2, 4, 20)

        val response = service.resize(actor, vm, ResizeVmRequest(vcpu = 1, ramGb = 8))

        assertEquals("vm.resize", response.operation.type)
        assertEquals(listOf(1, 8, 20), listOf(vm.pendingVcpu, vm.pendingRamGb, vm.pendingSsdGb))
        // 실제 사양은 작업이 끝난 뒤에 바뀐다
        assertEquals(listOf(2, 4, 20), listOf(vm.vcpu, vm.ramGb, vm.ssdGb))
        verifyOrder {
            // VM 잠금 → 끝나지 않은 작업 → 생성 잠금 순서다 (교착 방지)
            operationGuard.lock(vm)
            operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)
            createLock.lock("vm:create")
            placementService.requireCapacity(NODE, VmSpecRequest(0, 4, 0))
            vmRepository.saveAndFlush(vm)
            operationService.register(OperationType.VM_RESIZE, vm, USER_ID)
            infraClient.resizeVm(vm.id, InfraVmResizeRequest(vcpu = 1, memoryMb = 8192), OPERATION_ID)
            operationService.attachJob(OPERATION_ID, "job-1")
        }
    }

    @Test
    fun `보낸 값이 없거나 지금 사양과 같으면 400이다`() {
        val vm = activeVm()

        val empty = assertThrows<BusinessException> { service.resize(actor, vm, ResizeVmRequest()) }
        val same = assertThrows<BusinessException> { service.resize(actor, vm, ResizeVmRequest(vcpu = 2, ssdGb = 20)) }

        assertEquals(ErrorCode.VALIDATION_FAILED, empty.errorCode)
        assertEquals(ErrorCode.VALIDATION_FAILED, same.errorCode)
    }

    @Test
    fun `SSD를 줄이면 지금 값과 요청 값을 담아 422다`() {
        val error = assertThrows<BusinessException> { service.resize(actor, activeVm(), ResizeVmRequest(ssdGb = 10)) }

        assertEquals(ErrorCode.DISK_SHRINK_NOT_ALLOWED, error.errorCode)
        assertEquals(mapOf("current_ssd_gb" to 20, "requested_ssd_gb" to 10), error.details)
    }

    @Test
    fun `정지된 VM은 VM_EXPIRED, 만드는 중이면 VM_NOT_READY, 끝나지 않은 작업이 있으면 OPERATION_IN_PROGRESS다`() {
        val suspended = activeVm().apply { suspend() }
        val creating = newVm()
        val busy = activeVm()
        every { operationService.hasUnfinished(busy, VmRules.EXCLUSIVE_OPERATIONS) } returns true

        assertEquals(
            ErrorCode.VM_EXPIRED,
            assertThrows<BusinessException> {
                service.resize(actor, suspended, ResizeVmRequest(vcpu = 3))
            }.errorCode,
        )
        assertEquals(
            ErrorCode.VM_NOT_READY,
            assertThrows<BusinessException> {
                service.resize(actor, creating, ResizeVmRequest(vcpu = 3))
            }.errorCode,
        )
        assertEquals(
            ErrorCode.OPERATION_IN_PROGRESS,
            assertThrows<BusinessException> { service.resize(actor, busy, ResizeVmRequest(vcpu = 3)) }.errorCode,
        )
        verify(exactly = 0) { infraClient.resizeVm(any(), any(), any()) }
    }

    @Test
    fun `늘어나는 양이 한도를 넘으면 늘어나는 양을 requested로 담아 422이고 접수하지 않는다`() {
        val vm = activeVm()
        every { vmService.personalUsage(USER_ID) } returns VmUsage(2, 6, 20)

        val error = assertThrows<BusinessException> { service.resize(actor, vm, ResizeVmRequest(vcpu = 1, ramGb = 8)) }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
        assertEquals(mapOf("vcpu" to 0, "ram_gb" to 4, "ssd_gb" to 0), error.details?.get("requested"))
        assertEquals(listOf("ram_gb"), error.details?.get("exceeded"))
        assertEquals(null, vm.pendingRamGb)
    }

    @Test
    fun `이미 넘은 자원이라도 늘리지 않으면 줄이는 변경은 통과한다`() {
        val vm = activeVm()
        // v1에서 옮겨 와 RAM을 한도보다 많이 쓰는 사용자
        every { vmService.personalUsage(USER_ID) } returns VmUsage(2, 12, 20)

        service.resize(actor, vm, ResizeVmRequest(ramGb = 2))

        assertEquals(2, vm.pendingRamGb)
    }

    @Test
    fun `이미 넘은 자원을 더 늘리면 OVER_QUOTA_LEGACY다`() {
        every { vmService.personalUsage(USER_ID) } returns VmUsage(2, 12, 20)

        val error = assertThrows<BusinessException> { service.resize(actor, activeVm(), ResizeVmRequest(ramGb = 6)) }

        assertEquals(ErrorCode.OVER_QUOTA_LEGACY, error.errorCode)
    }

    @Test
    fun `관리자가 자기 개인 VM을 바꾸면 1인 한도를 적용하지 않는다`() {
        val vm = activeVm(owner = Owner.User(ADMIN_ID))
        every { operationService.register(OperationType.VM_RESIZE, any(), ADMIN_ID) } answers {
            Operation(OPERATION_ID, OperationType.VM_RESIZE, "grn:$ADMIN_ID:${vm.id}", vm.owner, ADMIN_ID, NOW)
        }

        service.resize(AdminActor(ADMIN_ID), vm, ResizeVmRequest(vcpu = 16))

        verify(exactly = 0) { vmService.personalUsage(any()) }
        assertEquals(16, vm.pendingVcpu)
    }

    @Test
    fun `운영체제 최소 사양보다 작게 줄이면 422다`() {
        every { imageService.find("ubuntu-24.04") } returns VmImage("ubuntu-24.04", "Ubuntu 24.04 LTS", 1, 2, 4)

        val error = assertThrows<BusinessException> { service.resize(actor, activeVm(), ResizeVmRequest(ramGb = 1)) }

        assertEquals(ErrorCode.BELOW_MIN_SPEC, error.errorCode)
    }

    private fun activeVm(owner: Owner = Owner.User(USER_ID)) = newVm(owner).apply { markActive() }

    private fun newVm(owner: Owner = Owner.User(USER_ID)) =
        Vm.create(
            id = "vm-k3m9x2p7q4ta",
            name = "내 서버",
            purpose = "개발",
            owner = owner,
            image = "ubuntu-24.04",
            vcpu = 2,
            ramGb = 4,
            ssdGb = 20,
            initialUsername = "ubuntu",
            initialPasswordEncrypted = "encrypted",
            createdBy = USER_ID,
            expiresAt = NOW,
            placement = VmPlacement(NODE, 120, "192.0.2.5"),
        )

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val ADMIN_ID = "user-z9y8x7w6v5t4"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val NODE = "node-1"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
