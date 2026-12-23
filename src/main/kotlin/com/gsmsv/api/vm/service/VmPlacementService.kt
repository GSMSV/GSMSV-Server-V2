package com.gsmsv.api.vm.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.node.InfraNodeStatus
import com.gsmsv.api.infra.node.NodeInfraClient
import com.gsmsv.api.vm.config.VmAddressRange
import com.gsmsv.api.vm.config.VmPlacementProperties
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmNodeSpecSum
import com.gsmsv.api.vm.repository.VmRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import kotlin.math.floor

private val log = KotlinLogging.logger {}

/** 새 VM의 사양. RAM·SSD는 GiB다 */
data class VmSpecRequest(
    val vcpu: Int,
    val ramGib: Int,
    val ssdGib: Int,
)

/**
 * 새 VM을 둘 노드와 VM 번호·내부 IP를 고른다 (Contracts-V2 `policies/kotlin-go-boundary.md` 4장, `policies/quota.md` 1·6장).
 *
 * 호출하는 쪽은 [com.gsmsv.api.vm.repository.VmCreateLock]을 잡은 트랜잭션 안에서 부른다.
 * 그래야 고른 번호·IP를 저장하기 전에 다른 요청이 같은 값을 고르지 않는다.
 */
@Service
class VmPlacementService(
    private val nodeInfraClient: NodeInfraClient,
    private val vmRepository: VmRepository,
    private val properties: VmPlacementProperties,
    private val addressRange: VmAddressRange,
) {
    /**
     * @throws BusinessException 세 자원이 함께 들어가는 노드가 없으면 422 `NO_NODE_CAPACITY`,
     *   Infra에서 노드 현황을 받지 못하면 503 `UPSTREAM_UNAVAILABLE`
     */
    fun place(spec: VmSpecRequest): VmPlacement {
        val node = selectNode(spec)
        return VmPlacement(node = node, vmid = nextVmid(), internalIp = nextInternalIp())
    }

    /**
     * 사양 변경으로 [increase]만큼 늘릴 자리가 [node]에 있는지 본다. VM은 노드를 옮기지 않는다 (Contracts-V2 `openapi/vm.yaml` 4.12).
     * 늘리는 자원이 없으면 Infra를 부르지 않는다.
     *
     * @throws BusinessException 자리가 없거나 그 노드가 닿지 않으면 422 `NO_NODE_CAPACITY`,
     *   Infra에서 노드 현황을 받지 못하면 503 `UPSTREAM_UNAVAILABLE`
     */
    fun requireCapacity(
        node: String,
        increase: VmSpecRequest,
    ) {
        if (increase.vcpu == 0 && increase.ramGib == 0 && increase.ssdGib == 0) return
        val nodes = nodeInfraClient.listNodes(refresh = true)
        val pending = pendingByNode()
        val free = nodes.firstOrNull { it.node == node }?.let { freeOf(it, pending[it.node]) }
        val fits =
            free != null &&
                free.vcpu >= increase.vcpu &&
                free.memoryMb >= increase.ramGib * MIB_PER_GIB &&
                free.ssdGb >= increase.ssdGib
        if (!fits) throw BusinessException(ErrorCode.NO_NODE_CAPACITY)
    }

    /** 세 자원이 모두 들어가는 노드 중 남은 RAM이 가장 큰 곳. 같으면 클론 대기 줄이 짧은 곳이다 */
    private fun selectNode(spec: VmSpecRequest): String {
        // 만들기 직전이라 캐시가 아니라 지금 값을 받는다
        val nodes = nodeInfraClient.listNodes(refresh = true)
        val pending = pendingByNode()
        return nodes
            .mapNotNull { freeOf(it, pending[it.node]) }
            .filter { it.vcpu >= spec.vcpu && it.memoryMb >= spec.ramGib * MIB_PER_GIB && it.ssdGb >= spec.ssdGib }
            .maxWithOrNull(compareBy<NodeFree> { it.memoryMb }.thenByDescending { it.cloneQueueLength })
            ?.node
            ?: throw BusinessException(ErrorCode.NO_NODE_CAPACITY)
    }

    /**
     * 아직 Proxmox 집계에 없을 수 있어 노드 여유에서 따로 뺄 양: 만드는 중인 VM의 사양 + 끝나지 않은 사양 변경이 늘리는 양.
     * 이미 Proxmox에 반영됐으면 두 번 빠지지만, 넘치게 넣는 것보다 낫다
     */
    private fun pendingByNode(): Map<String, VmNodeSpecSum> =
        (vmRepository.sumSpecByNode(setOf(VmStatus.CREATING)) + vmRepository.sumPendingIncreaseByNode())
            .groupBy { it.node }
            .mapValues { (node, sums) ->
                VmNodeSpecSum(node, sums.sumOf { it.vcpu }, sums.sumOf { it.ramGb }, sums.sumOf { it.ssdGb })
            }

    /** 할당 상한(quota.md 1장)에서 이미 준 사양을 뺀 여유. 닿지 않거나 값을 모르는 노드는 고르지 않는다 */
    private fun freeOf(
        node: InfraNodeStatus,
        pending: VmNodeSpecSum?,
    ): NodeFree? {
        if (!node.online) return null
        val total = node.total ?: return null
        val configured = node.configured ?: return null
        // 논리 스레드 수가 아니라 물리 코어 수에 곱한다 (quota.md 1장). 관리자 노드 현황(11.13)과 같은 기준이다
        val vcpuCap = floor(total.cpuCores * properties.cpuOvercommit).toLong()
        val memoryCap = total.memoryMb - properties.reservedMemoryMb
        val ssdCap = floor(total.ssdGb * properties.ssdUsableRatio).toLong()
        return NodeFree(
            node = node.node,
            vcpu = vcpuCap - configured.vcpu - (pending?.vcpu ?: 0),
            memoryMb = memoryCap - configured.memoryMb - (pending?.ramGb ?: 0) * MIB_PER_GIB,
            ssdGb = ssdCap - configured.ssdGb - (pending?.ssdGb ?: 0),
            cloneQueueLength = node.cloneQueueLength,
        )
    }

    private fun nextVmid(): Int {
        val used = vmRepository.findUsedVmids().toSet()
        return (properties.vmidFirst..properties.vmidLast).firstOrNull { it !in used }
            ?: exhausted("VM 번호 범위(gsmsv.vm.placement.vmid-first·last)를 모두 썼다")
    }

    private fun nextInternalIp(): String {
        val used = vmRepository.findUsedInternalIps().toSet()
        val first = Ipv4.toLong(addressRange.first)
        val last = Ipv4.toLong(addressRange.last)
        return (first..last).asSequence().map(Ipv4::format).firstOrNull { it !in used }
            ?: exhausted("내부 IP 대역(gsmsv.vm.placement.internal-ip-first·last)을 모두 썼다")
    }

    private fun exhausted(reason: String): Nothing {
        // 운영 설정을 늘려야 하는 일이라 사용자에게는 원인을 드러내지 않는다
        log.error { "VM을 만들 수 없다: $reason" }
        throw BusinessException(ErrorCode.INTERNAL)
    }

    private data class NodeFree(
        val node: String,
        val vcpu: Long,
        val memoryMb: Long,
        val ssdGb: Long,
        val cloneQueueLength: Int,
    )

    private companion object {
        const val MIB_PER_GIB = 1024L
    }
}

/** 점 네 칸 IPv4 문자열과 숫자를 바꾼다. 내부 IP 대역 안에서 다음 주소를 찾는 데 쓴다 */
internal object Ipv4 {
    private val PATTERN = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")

    fun toLong(address: String): Long {
        require(PATTERN.matches(address)) { "IPv4 주소 형식이 아닙니다: $address" }
        return address.split('.').fold(0L) { acc, part -> (acc shl 8) or part.toLong() }
    }

    fun format(value: Long): String = (3 downTo 0).joinToString(".") { ((value shr (it * 8)) and 0xff).toString() }
}
