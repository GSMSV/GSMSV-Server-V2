package com.gsmsv.api.monitoring.dto

/**
 * 관리자 노드 자원 현황(11.13)의 노드 하나. 관리자 API라 노드 이름을 넣는다 (monitoring 명세의 예외).
 *
 * 노드가 오프라인이면 [usage]는 null이고 [allocation]의 `allocatable`도 null이다 (Contracts-V2 #98).
 */
data class InfraNodeResponse(
    val node: String,
    val online: Boolean,
    val usage: InfraNodeUsageResponse?,
    val allocation: InfraNodeAllocationResponse,
    val cloneQueueLength: Int,
)

/** 노드 실사용량. 메모리는 GiB다 */
data class InfraNodeUsageResponse(
    val cpuPercent: Double,
    val memoryUsedGb: Double,
    val memoryTotalGb: Double,
    val uptimeSec: Long,
)

data class InfraNodeAllocationResponse(
    val vcpu: AllocationResponse,
    val ramGb: AllocationResponse,
    val ssdGb: AllocationResponse,
)

/** [allocated]는 관리 VM에 준 양, [allocatable]은 관리 VM에 줄 수 있는 총량이다. 남은 여유는 둘의 차이다 */
data class AllocationResponse(
    val allocated: Number,
    val allocatable: Number?,
)

data class InfraNodeListResponse(
    val items: List<InfraNodeResponse>,
)

/** 노드별 VM 목록(11.15)의 VM 하나. [grn]은 `managed`일 때만 준다 */
data class NodeVmResponse(
    val vmid: Int,
    val proxmoxName: String,
    val classification: String,
    val grn: String?,
)

data class NodeVmListResponse(
    val items: List<NodeVmResponse>,
)
