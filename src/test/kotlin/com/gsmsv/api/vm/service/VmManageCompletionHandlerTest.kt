package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.infra.vm.InfraVmState
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.infra.vm.VmPower
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.FirewallRuleService
import com.gsmsv.api.network.service.PortForwardService
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationStage
import com.gsmsv.api.operation.domain.OperationStatus
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.domain.VmStatus
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals

/** 사양 변경·삭제 작업이 끝났을 때의 처리 ([VmResizeCompletionHandler], [VmDeleteCompletionHandler]) */
class VmManageCompletionHandlerTest {
    private val vmReader = mockk<VmResourceReader>()
    private val sender = mockk<NotificationSender>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val domainService = mockk<DomainService>(relaxed = true)
    private val portForwardService = mockk<PortForwardService>(relaxed = true)
    private val firewallRuleService = mockk<FirewallRuleService>(relaxed = true)
    private val loader = ServiceResourceLoader(AuthorizationPolicy(mockk()), mockk(relaxed = true))
    private val resizeHandler = VmResizeCompletionHandler(loader, vmReader, infraClient, sender)
    private val deleteHandler =
        VmDeleteCompletionHandler(
            loader,
            vmReader,
            domainService,
            portForwardService,
            firewallRuleService,
            sender,
            Clock.fixed(NOW, ZoneOffset.UTC),
        )

    init {
        every { vmReader.type } returns ResourceType.VM
    }

    @Test
    fun `사양 변경이 성공하면 가상화 서버의 실제 사양으로 맞추고 목표 값을 지운다`() {
        val vm = resizingVm()
        every { vmReader.findById(VM_ID) } returns vm
        every { infraClient.getVm(VM_ID) } returns state(vcpu = 4, memoryMb = 8192, ssdGb = 40)

        resizeHandler.onFinished(operation(vm, OperationType.VM_RESIZE, OperationStatus.SUCCEEDED))

        assertEquals(listOf(4, 8, 40), listOf(vm.vcpu, vm.ramGb, vm.ssdGb))
        assertEquals(null, vm.pendingVcpu)
        verify(exactly = 0) { sender.send(any(), any()) }
    }

    @Test
    fun `사양 변경이 실패해도 디스크만 늘어난 실제 값으로 맞추고 실패를 알린다`() {
        val vm = resizingVm()
        every { vmReader.findById(VM_ID) } returns vm
        // 1.5 GiB처럼 나누어떨어지지 않으면 올려서 센다
        every { infraClient.getVm(VM_ID) } returns state(vcpu = 2, memoryMb = 4608, ssdGb = 40)
        val message = slot<NotificationMessage>()

        resizeHandler.onFinished(operation(vm, OperationType.VM_RESIZE, OperationStatus.FAILED))

        assertEquals(listOf(2, 5, 40), listOf(vm.vcpu, vm.ramGb, vm.ssdGb))
        assertEquals(null, vm.pendingSsdGb)
        verify { sender.send(Owner.User(USER_ID), capture(message)) }
        assertEquals(NotificationCategory.RESOURCE_FAILED, message.captured.category)
    }

    @Test
    fun `실제 사양을 읽지 못하면 예외로 마무리를 미루고, VM이 없으면 목표 값만 지운다`() {
        val vm = resizingVm()
        every { vmReader.findById(VM_ID) } returns vm
        every { infraClient.getVm(VM_ID) } throws BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)

        assertThrows<BusinessException> { resizeHandler.onFinished(operation(vm, OperationType.VM_RESIZE, OperationStatus.SUCCEEDED)) }
        assertEquals(8, vm.pendingRamGb)

        every { infraClient.getVm(VM_ID) } returns null
        resizeHandler.onFinished(operation(vm, OperationType.VM_RESIZE, OperationStatus.SUCCEEDED))
        assertEquals(null, vm.pendingRamGb)
        assertEquals(4, vm.ramGb)
    }

    @Test
    fun `삭제가 성공하면 deleted로 남기고 도메인 기록을 지운 뒤 팀원 전원에게 알린다`() {
        val vm = activeVm(Owner.Team(TEAM_ID)).apply { startDeleting() }
        every { vmReader.findById(VM_ID) } returns vm
        val message = slot<NotificationMessage>()

        deleteHandler.onFinished(operation(vm, OperationType.VM_DELETE, OperationStatus.SUCCEEDED))

        assertEquals(VmStatus.DELETED, vm.status)
        assertEquals(NOW, vm.deletedAt)
        verify { domainService.removeAllOf(vm) }
        verify { portForwardService.removeAllOf(vm) }
        verify { firewallRuleService.removeAllOf(vm) }
        verify { sender.send(Owner.Team(TEAM_ID), capture(message)) }
        assertEquals(NotificationCategory.DELETED, message.captured.category)
    }

    @Test
    fun `삭제가 실패하면 deleting에 그대로 두고 실패를 알린다`() {
        val vm = activeVm(Owner.User(USER_ID)).apply { startDeleting() }
        every { vmReader.findById(VM_ID) } returns vm
        val message = slot<NotificationMessage>()

        deleteHandler.onFinished(operation(vm, OperationType.VM_DELETE, OperationStatus.FAILED))

        assertEquals(VmStatus.DELETING, vm.status)
        verify(exactly = 0) { domainService.removeAllOf(any()) }
        verify(exactly = 0) { portForwardService.removeAllOf(any()) }
        verify(exactly = 0) { firewallRuleService.removeAllOf(any()) }
        verify { sender.send(Owner.User(USER_ID), capture(message)) }
        assertEquals(NotificationCategory.RESOURCE_FAILED, message.captured.category)
    }

    private fun resizingVm() = activeVm(Owner.User(USER_ID)).apply { requestResize(4, 8, 40) }

    private fun activeVm(owner: Owner) =
        Vm
            .create(
                id = VM_ID,
                name = "주문 서버",
                purpose = "주문 API 운영",
                owner = owner,
                image = "ubuntu-24.04",
                vcpu = 2,
                ramGb = 4,
                ssdGb = 20,
                initialUsername = "ubuntu",
                initialPasswordEncrypted = "encrypted",
                createdBy = USER_ID,
                expiresAt = NOW.plusSeconds(86_400),
                placement = VmPlacement("node-a", 101, "192.0.2.23"),
            ).apply { markActive() }

    private fun state(
        vcpu: Int,
        memoryMb: Int,
        ssdGb: Int,
    ) = InfraVmState(
        id = VM_ID,
        node = "node-a",
        vmid = 101,
        power = VmPower.RUNNING,
        vcpu = vcpu,
        memoryMb = memoryMb,
        ssdGb = ssdGb,
        lock = null,
        provisioned = true,
        observedAt = NOW,
        restartRequired = true,
    )

    private fun operation(
        vm: Vm,
        type: OperationType,
        status: OperationStatus,
    ) = Operation("op-7w8k9q0p1a2s", type, "grn:${vm.owner.id}:${vm.id}", vm.owner, USER_ID, NOW).apply {
        val error = if (status == OperationStatus.FAILED) OperationError("OPERATION_FAILED", "실패", retryable = false) else null
        report(status, OperationStage.RUNNING, 0, error, NOW)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
        const val VM_ID = "vm-k3m9x2p7q4ta"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
