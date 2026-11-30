package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.grn.ResourceType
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
import java.time.Instant
import kotlin.test.assertEquals

class VmCreateCompletionHandlerTest {
    private val vmReader = mockk<VmResourceReader>()
    private val sender = mockk<NotificationSender>(relaxed = true)
    private val loader = ServiceResourceLoader(AuthorizationPolicy(mockk()), mockk(relaxed = true))
    private val handler = VmCreateCompletionHandler(loader, vmReader, sender)

    init {
        every { vmReader.type } returns ResourceType.VM
    }

    @Test
    fun `성공하면 만들 때 정한 내부 IP로 active가 되고 소유자에게 알린다`() {
        val vm = vm(Owner.Team(TEAM_ID))
        every { vmReader.findById(VM_ID) } returns vm
        val message = slot<NotificationMessage>()

        handler.onFinished(operation(vm, OperationStatus.SUCCEEDED))

        assertEquals(VmStatus.ACTIVE, vm.status)
        assertEquals("192.0.2.23", vm.internalIp)
        verify { sender.send(Owner.Team(TEAM_ID), capture(message)) }
        assertEquals(NotificationCategory.RESOURCE_CREATED, message.captured.category)
        assertEquals("grn:$TEAM_ID:$VM_ID", message.captured.resource?.grn)
    }

    @Test
    fun `실패하거나 취소되면 failed가 되고 실패를 알린다`() {
        for (status in listOf(OperationStatus.FAILED, OperationStatus.CANCELED)) {
            val vm = vm(Owner.User(USER_ID))
            every { vmReader.findById(VM_ID) } returns vm

            handler.onFinished(operation(vm, status))

            assertEquals(VmStatus.FAILED, vm.status)
        }
        val messages = mutableListOf<NotificationMessage>()
        verify(exactly = 2) { sender.send(Owner.User(USER_ID), capture(messages)) }
        assertEquals(listOf(NotificationCategory.RESOURCE_FAILED, NotificationCategory.RESOURCE_FAILED), messages.map { it.category })
    }

    @Test
    fun `대상 VM이 없거나 이미 creating이 아니면 아무것도 하지 않는다`() {
        val vm = vm(Owner.User(USER_ID))
        val operation = operation(vm, OperationStatus.SUCCEEDED)

        every { vmReader.findById(VM_ID) } returns null
        handler.onFinished(operation)

        vm.markFailed()
        every { vmReader.findById(VM_ID) } returns vm
        handler.onFinished(operation)

        assertEquals(VmStatus.FAILED, vm.status)
        verify(exactly = 0) { sender.send(any(), any()) }
    }

    private fun vm(owner: Owner) =
        Vm.create(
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
        )

    private fun operation(
        vm: Vm,
        status: OperationStatus,
    ) = Operation("op-7w8k9q0p1a2s", OperationType.VM_CREATE, "grn:${vm.owner.id}:${vm.id}", vm.owner, USER_ID, NOW).apply {
        val error = if (status == OperationStatus.FAILED) OperationError("OPERATION_FAILED", "실패", retryable = false) else null
        report(status, OperationStage.NETWORKING, 0, error, NOW)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
        const val VM_ID = "vm-k3m9x2p7q4ta"
        val NOW: Instant = Instant.parse("2026-11-30T00:00:00Z")
    }
}
