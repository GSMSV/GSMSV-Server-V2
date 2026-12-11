package com.gsmsv.api.monitoring.service

import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.infra.node.InfraNodeStatus
import com.gsmsv.api.infra.node.InfraNodeVm
import com.gsmsv.api.infra.node.NodeInfraClient
import com.gsmsv.api.monitoring.dto.AllocationResponse
import com.gsmsv.api.monitoring.dto.InfraNodeAllocationResponse
import com.gsmsv.api.monitoring.dto.InfraNodeResponse
import com.gsmsv.api.monitoring.dto.InfraNodeUsageResponse
import com.gsmsv.api.monitoring.dto.NodeVmResponse
import com.gsmsv.api.vm.config.VmPlacementProperties
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.service.VmResourceReader
import com.gsmsv.api.vm.service.VmService
import com.gsmsv.api.vm.service.VmUsage
import org.springframework.stereotype.Service
import kotlin.math.floor

/** 노드별 VM 목록(11.15)의 분류. JSON 값은 이름의 소문자다 */
enum class NodeVmClassification {
    /** GSMSV가 관리하는 VM */
    MANAGED,

    /** 이름은 VM id인데 맞는 DB 기록이 없는 VM (지우다 남은 VM 등) */
    ORPHAN,

    /** GSMSV와 상관없는 VM과 템플릿 */
    UNMANAGED,
}

/**
 * 관리자 인프라 현황: 노드 자원 현황(11.13), 노드별 VM 목록(11.15).
 *
 * 관리자 판단은 controller가 [com.gsmsv.api.global.authorization.PlatformLoader]로 끝낸다.
 * Go 호출이 있으므로 트랜잭션을 걸지 않는다. DB는 VM 도메인 service와 `listVisible`로만 읽는다.
 */
@Service
class AdminInfraService(
    private val nodeInfraClient: NodeInfraClient,
    private val vmService: VmService,
    private val loader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val placement: VmPlacementProperties,
) {
    /**
     * 노드마다 실사용량과 할당 현황. 닿지 않는 노드도 `online: false`로 넣는다.
     *
     * @throws BusinessException Infra에서 노드 현황을 받지 못하면 503 `UPSTREAM_UNAVAILABLE`
     */
    fun listNodes(): List<InfraNodeResponse> {
        // 관리자 화면은 10초 캐시로 충분하다 (Contracts-V2 internal 13.8)
        val nodes = nodeInfraClient.listNodes(refresh = false)
        val allocated = vmService.allocatedByNode()
        return nodes.map { toResponse(it, allocated[it.node] ?: NO_ALLOCATION) }
    }

    /**
     * 그 노드에 실제로 있는 VM과 분류. `vmid` 오름차순이다.
     *
     * @throws BusinessException Infra가 맡은 노드가 아니면 404 `RESOURCE_NOT_FOUND`,
     *   그 노드가 응답하지 않으면 503 `UPSTREAM_UNAVAILABLE`
     */
    fun listNodeVms(
        actor: Actor,
        node: String,
    ): List<NodeVmResponse> {
        // 노드 이름이 될 수 없는 값은 Go에 보내지 않는다. 그런 노드는 없으므로 404다
        if (!NODE_NAME.matches(node)) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        val vms = nodeInfraClient.listVms(node) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        val records = loader.listVisible(actor, vmReader).associateBy { it.id }
        return vms.items.sortedBy { it.vmid }.map { toResponse(node, it, records) }
    }

    private fun toResponse(
        node: InfraNodeStatus,
        allocated: VmUsage,
    ): InfraNodeResponse =
        InfraNodeResponse(
            node = node.node,
            online = node.online,
            usage = usageOf(node),
            allocation = allocationOf(node, allocated),
            cloneQueueLength = node.cloneQueueLength,
        )

    private fun usageOf(node: InfraNodeStatus): InfraNodeUsageResponse? {
        if (!node.online) return null
        val usage = node.usage ?: return null
        val total = node.total ?: return null
        return InfraNodeUsageResponse(
            cpuPercent = usage.cpuPercent,
            memoryUsedGb = usage.memoryUsedMb.toDouble() / MIB_PER_GIB,
            memoryTotalGb = total.memoryMb.toDouble() / MIB_PER_GIB,
            uptimeSec = usage.uptimeSec,
        )
    }

    /** `allocated`는 DB 값이라 늘 있다. `allocatable`은 노드 총량을 알아야 해서 오프라인이면 null이다 */
    private fun allocationOf(
        node: InfraNodeStatus,
        allocated: VmUsage,
    ): InfraNodeAllocationResponse {
        val total = node.total
        val configured = node.configured
        if (!node.online || total == null || configured == null) {
            return InfraNodeAllocationResponse(
                vcpu = AllocationResponse(allocated.vcpu, null),
                ramGb = AllocationResponse(allocated.ramGib, null),
                ssdGb = AllocationResponse(allocated.ssdGib, null),
            )
        }
        // 할당 상한(Contracts-V2 `policies/quota.md` 1장): CPU는 물리 코어 수의 배수, RAM은 1배, SSD는 풀 용량의 비율
        val vcpu =
            allocatable(
                cap = floor(total.cpuCores * placement.cpuOvercommit).toLong(),
                configured = configured.vcpu.toLong(),
                managed = allocated.vcpu.toLong(),
            )
        val ramMb = allocatable(cap = total.memoryMb, configured = configured.memoryMb, managed = allocated.ramGib * MIB_PER_GIB)
        val ssd =
            allocatable(
                cap = floor(total.ssdGb * placement.ssdUsableRatio).toLong(),
                configured = configured.ssdGb,
                managed = allocated.ssdGib.toLong(),
            )
        return InfraNodeAllocationResponse(
            vcpu = AllocationResponse(allocated.vcpu, vcpu),
            ramGb = AllocationResponse(allocated.ramGib, ramMb.toDouble() / MIB_PER_GIB),
            ssdGb = AllocationResponse(allocated.ssdGib, ssd),
        )
    }

    /**
     * 관리 VM에 줄 수 있는 총량 = 할당 상한 − 관리 밖 VM 몫(Proxmox 설정 합계 − 관리 VM DB 합계).
     * 만드는 중이거나 늘리는 중인 VM은 DB 합계가 Proxmox보다 커서 관리 밖 몫이 음수가 될 수 있다. 그때는 0으로 본다
     */
    private fun allocatable(
        cap: Long,
        configured: Long,
        managed: Long,
    ): Long = (cap - (configured - managed).coerceAtLeast(0)).coerceAtLeast(0)

    private fun toResponse(
        node: String,
        vm: InfraNodeVm,
        records: Map<String, Vm>,
    ): NodeVmResponse {
        val record = records[vm.name]
        val classification =
            when {
                vm.template || !IdParser.isServiceResourceId(vm.name, ResourceType.VM) -> NodeVmClassification.UNMANAGED

                // VM은 노드를 옮기지 않으므로 기록과 다른 곳에 있으면 기록의 VM이 아니다.
                // v1에서 옮겨 온 VM처럼 기록에 노드·번호가 없으면 비교할 수 없어 id만 본다.
                // 고아로 내보내면 관리자가 살아 있는 VM을 지울 수 있다
                record != null &&
                    (record.node == null || record.node == node) &&
                    (record.vmid == null || record.vmid == vm.vmid) -> NodeVmClassification.MANAGED

                else -> NodeVmClassification.ORPHAN
            }
        return NodeVmResponse(
            vmid = vm.vmid,
            proxmoxName = vm.name,
            classification = classification.name.lowercase(),
            grn =
                if (classification == NodeVmClassification.MANAGED &&
                    record != null
                ) {
                    GrnParser.format(record.owner.id, record.id)
                } else {
                    null
                },
        )
    }

    private companion object {
        const val MIB_PER_GIB = 1024L
        val NO_ALLOCATION = VmUsage(vcpu = 0, ramGib = 0, ssdGib = 0)

        // Proxmox 노드 이름은 호스트 이름이다
        val NODE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9.-]{0,62}$")
    }
}
