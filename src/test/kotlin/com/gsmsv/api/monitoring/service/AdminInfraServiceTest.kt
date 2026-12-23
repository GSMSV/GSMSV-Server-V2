package com.gsmsv.api.monitoring.service

import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.node.FakeNodeInfraClient
import com.gsmsv.api.infra.node.InfraNodeConfigured
import com.gsmsv.api.infra.node.InfraNodeStatus
import com.gsmsv.api.infra.node.InfraNodeTotal
import com.gsmsv.api.infra.node.InfraNodeUsage
import com.gsmsv.api.infra.node.InfraNodeVm
import com.gsmsv.api.monitoring.dto.AllocationResponse
import com.gsmsv.api.monitoring.dto.InfraNodeAllocationResponse
import com.gsmsv.api.monitoring.dto.InfraNodeResponse
import com.gsmsv.api.monitoring.dto.InfraNodeUsageResponse
import com.gsmsv.api.monitoring.dto.NodeVmResponse
import com.gsmsv.api.vm.config.VmPlacementProperties
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.service.VmResourceReader
import com.gsmsv.api.vm.service.VmService
import com.gsmsv.api.vm.service.VmUsage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import kotlin.test.assertEquals

class AdminInfraServiceTest {
    private val nodeInfraClient = FakeNodeInfraClient()
    private val vmService = mockk<VmService>()
    private val loader = mockk<ServiceResourceLoader>()
    private val vmReader = mockk<VmResourceReader>()
    private val service = AdminInfraService(nodeInfraClient, vmService, loader, vmReader, VmPlacementProperties())
    private val actor = AdminActor(ADMIN)

    @Test
    fun `온라인 노드는 실사용량과 할당 상한에서 관리 밖 몫을 뺀 할당 가능량을 준다`() {
        nodeInfraClient.setNodes(
            listOf(
                InfraNodeStatus(
                    node = "node-a",
                    online = true,
                    observedAt = OBSERVED_AT,
                    total = InfraNodeTotal(cpuCores = 16, cpuThreads = 32, memoryMb = 131_072, ssdGb = 1_000),
                    usage = InfraNodeUsage(cpuPercent = 23.5, memoryUsedMb = 61_440, uptimeSec = 1_209_600),
                    // 관리 VM 합계(10 vCPU, 16 GiB, 200 GB)에 관리 밖 VM 4 vCPU, 8 GiB, 100 GB가 더해진 값
                    configured = InfraNodeConfigured(vcpu = 14, memoryMb = 24_576, ssdGb = 300),
                    cloneQueueLength = 2,
                ),
            ),
        )
        every { vmService.allocatedByNode() } returns mapOf("node-a" to VmUsage(vcpu = 10, ramGib = 16, ssdGib = 200))

        val node = service.listNodes().single()

        assertEquals(
            InfraNodeResponse(
                node = "node-a",
                online = true,
                usage = InfraNodeUsageResponse(cpuPercent = 23.5, memoryUsedGb = 60.0, memoryTotalGb = 128.0, uptimeSec = 1_209_600),
                allocation =
                    InfraNodeAllocationResponse(
                        // 물리 코어 16 × 2 = 32에서 관리 밖 4
                        vcpu = AllocationResponse(10, 28L),
                        // 128 GiB × 1에서 관리 밖 8 GiB
                        ramGb = AllocationResponse(16, 120.0),
                        // 1000 GB × 0.8 = 800에서 관리 밖 100
                        ssdGb = AllocationResponse(200, 700L),
                    ),
                cloneQueueLength = 2,
            ),
            node,
        )
        assertEquals(listOf(false), nodeInfraClient.listCalls)
    }

    @Test
    fun `오프라인 노드는 usage와 allocatable이 null이고 allocated는 DB 합계를 준다`() {
        nodeInfraClient.setNodes(listOf(InfraNodeStatus(node = "node-b", online = false, observedAt = OBSERVED_AT, cloneQueueLength = 1)))
        every { vmService.allocatedByNode() } returns mapOf("node-b" to VmUsage(vcpu = 2, ramGib = 4, ssdGib = 20))

        val node = service.listNodes().single()

        assertEquals(
            InfraNodeResponse(
                node = "node-b",
                online = false,
                usage = null,
                allocation =
                    InfraNodeAllocationResponse(
                        vcpu = AllocationResponse(2, null),
                        ramGb = AllocationResponse(4, null),
                        ssdGb = AllocationResponse(20, null),
                    ),
                cloneQueueLength = 1,
            ),
            node,
        )
    }

    @Test
    fun `관리 VM이 없는 노드의 allocated는 0이다`() {
        every { vmService.allocatedByNode() } returns emptyMap()

        val allocation = service.listNodes().single().allocation

        assertEquals(listOf(0, 0, 0), listOf(allocation.vcpu, allocation.ramGb, allocation.ssdGb).map { it.allocated })
    }

    @Test
    fun `DB 합계가 Proxmox 설정 합계보다 크면 관리 밖 몫을 0으로 보고 할당 상한을 그대로 준다`() {
        nodeInfraClient.setNodes(
            listOf(
                InfraNodeStatus(
                    node = "node-a",
                    online = true,
                    observedAt = OBSERVED_AT,
                    total = InfraNodeTotal(cpuCores = 4, cpuThreads = 8, memoryMb = 8_192, ssdGb = 100),
                    usage = InfraNodeUsage(cpuPercent = 0.0, memoryUsedMb = 0, uptimeSec = 0),
                    // 만드는 중인 VM이 아직 Proxmox에 없다
                    configured = InfraNodeConfigured(vcpu = 0, memoryMb = 0, ssdGb = 0),
                    cloneQueueLength = 0,
                ),
            ),
        )
        every { vmService.allocatedByNode() } returns mapOf("node-a" to VmUsage(vcpu = 2, ramGib = 2, ssdGib = 20))

        val allocation = service.listNodes().single().allocation

        assertEquals(
            InfraNodeAllocationResponse(AllocationResponse(2, 8L), AllocationResponse(2, 8.0), AllocationResponse(20, 80L)),
            allocation,
        )
    }

    @Test
    fun `노드별 VM을 vmid 순으로 관리·고아·관리 밖으로 나눈다`() {
        val managed = vm(MANAGED_ID, VmPlacement("node-a", 101, "198.51.100.10"))
        val elsewhere = vm(OTHER_NODE_ID, VmPlacement("node-b", 102, "198.51.100.11"))
        val otherVmid = vm(OTHER_VMID_ID, VmPlacement("node-a", 999, "198.51.100.12"))
        every { loader.listVisible(actor, vmReader) } returns listOf(managed, elsewhere, otherVmid)
        nodeInfraClient.setNodeVms(
            "node-a",
            listOf(
                InfraNodeVm(9000, "ubuntu-template", template = true),
                InfraNodeVm(150, "monitoring", template = false),
                InfraNodeVm(104, OTHER_VMID_ID, template = false),
                InfraNodeVm(103, OTHER_NODE_ID, template = false),
                InfraNodeVm(102, NO_RECORD_ID, template = false),
                InfraNodeVm(101, MANAGED_ID, template = false),
                InfraNodeVm(105, "", template = false),
                InfraNodeVm(106, MANAGED_ID, template = true),
            ),
        )

        val vms = service.listNodeVms(actor, "node-a")

        assertEquals(
            listOf(
                NodeVmResponse(101, MANAGED_ID, "managed", "grn:$OWNER:$MANAGED_ID"),
                NodeVmResponse(102, NO_RECORD_ID, "orphan", null),
                NodeVmResponse(103, OTHER_NODE_ID, "orphan", null),
                NodeVmResponse(104, OTHER_VMID_ID, "orphan", null),
                NodeVmResponse(105, "", "unmanaged", null),
                NodeVmResponse(106, MANAGED_ID, "unmanaged", null),
                NodeVmResponse(150, "monitoring", "unmanaged", null),
                NodeVmResponse(9000, "ubuntu-template", "unmanaged", null),
            ),
            vms,
        )
    }

    @Test
    fun `노드·번호를 모르는 기록(v1에서 옮겨 온 VM)은 id만 맞으면 관리 VM이다`() {
        every { loader.listVisible(actor, vmReader) } returns listOf(vm(LEGACY_ID, placement = null))
        nodeInfraClient.setNodeVms("node-a", listOf(InfraNodeVm(120, LEGACY_ID, template = false)))

        val vms = service.listNodeVms(actor, "node-a")

        assertEquals(listOf(NodeVmResponse(120, LEGACY_ID, "managed", "grn:$OWNER:$LEGACY_ID")), vms)
    }

    @Test
    fun `Infra가 맡지 않은 노드면 404 RESOURCE_NOT_FOUND이고 DB를 읽지 않는다`() {
        val e = assertThrows<BusinessException> { service.listNodeVms(actor, "node-x") }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, e.errorCode)
        verify(exactly = 0) { loader.listVisible(any(), any<VmResourceReader>()) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "-node", "node/a", "node a", "노드"])
    fun `노드 이름이 될 수 없는 값은 Go에 보내지 않고 404다`(node: String) {
        nodeInfraClient.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE))

        val e = assertThrows<BusinessException> { service.listNodeVms(actor, node) }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, e.errorCode)
    }

    @Test
    fun `그 노드가 응답하지 않으면 503 UPSTREAM_UNAVAILABLE을 그대로 던진다`() {
        nodeInfraClient.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE))

        val e = assertThrows<BusinessException> { service.listNodeVms(actor, "node-a") }

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, e.errorCode)
    }

    private fun vm(
        id: String,
        placement: VmPlacement?,
    ) = Vm.create(
        id = id,
        name = "웹 서버",
        purpose = null,
        owner = Owner.User(OWNER),
        image = "ubuntu-24.04",
        vcpu = 1,
        ramGb = 1,
        ssdGb = 10,
        initialUsername = "ubuntu",
        initialPasswordEncrypted = "encrypted",
        createdBy = OWNER,
        expiresAt = Instant.parse("2027-01-01T00:00:00Z"),
        placement = placement,
    )

    private companion object {
        const val ADMIN = "user-a1b2c3d4e5f6"
        const val OWNER = "user-b2c3d4e5f6g7"
        const val MANAGED_ID = "vm-k3m9x2p7q4ta"
        const val NO_RECORD_ID = "vm-7p2q9x4m3kta"
        const val OTHER_NODE_ID = "vm-a2b3c4d5e6f7"
        const val OTHER_VMID_ID = "vm-b3c4d5e6f7g8"
        const val LEGACY_ID = "vm-m3k9x2p7q4ta"
        val OBSERVED_AT: Instant = Instant.parse("2026-11-12T09:00:05Z")
    }
}
