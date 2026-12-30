package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 소유자가 쓰고 있는 VM 사양 합계 */
data class VmUsage(
    val vcpu: Int,
    val ramGib: Int,
    val ssdGib: Int,
)

@Service
class VmService(
    private val vmRepository: VmRepository,
) {
    /** 개인 VM 사용량 합계. 내 한도(4.2)가 읽는다 */
    @Transactional(readOnly = true)
    fun personalUsage(userId: String): VmUsage = usageOf(Vm.OwnerType.USER, userId)

    @Transactional(readOnly = true)
    fun teamUsage(teamId: String): VmUsage = usageOf(Vm.OwnerType.TEAM, teamId)

    /**
     * 노드 이름 → 그 노드에 있는 관리 VM의 할당 합계. 관리자 노드 현황(11.13)의 `allocated`다.
     * 개인·팀 한도와 같은 기준(Contracts-V2 `policies/quota.md` 1장)으로 센다. VM이 없는 노드는 빠진다
     */
    @Transactional(readOnly = true)
    fun allocatedByNode(): Map<String, VmUsage> =
        vmRepository.sumAllocatedByNode(QUOTA_STATUSES).associate {
            it.node to VmUsage(vcpu = it.vcpu.toInt(), ramGib = it.ramGb.toInt(), ssdGib = it.ssdGb.toInt())
        }

    /**
     * VM id → 내부 IP. 활성 도메인 전체로 HTTPS 라우트를 만들 때처럼 DB 전체로 선언형 상태를 만드는 데만 쓴다.
     * 권한 판단을 거친 자원 객체가 아니므로 사용자 응답에 쓰지 않는다. 지워졌거나 삭제 중이거나 내부 IP가 없는 VM은 빠진다.
     * 삭제 중인 VM을 빼야 VM 삭제가 다시 보내는 라우트 목록에서 그 VM의 라우트가 회수된다.
     */
    @Transactional(readOnly = true)
    fun internalIpsOf(vmIds: Collection<String>): Map<String, String> =
        if (vmIds.isEmpty()) {
            emptyMap()
        } else {
            vmRepository.findInternalIps(vmIds, setOf(VmStatus.DELETING)).associate { it.vmId to it.internalIp }
        }

    /**
     * 포트·방화벽 원하는 상태를 다시 보낼 VM id (내부 API 공통 규약 7장). 내부 IP가 있는 가동 중·만료 정지 VM이다.
     * 삭제 중인 VM은 회수한 룰이 되살아나므로 뺀다. 만드는 중이거나 만들지 못한 VM은 포트를 열 수 없어 보낼 상태가 없고, Infra가 방화벽 요청을 거절한다
     */
    @Transactional(readOnly = true)
    fun networkVmIds(): List<String> = vmRepository.findNetworkVmIds(setOf(VmStatus.ACTIVE, VmStatus.SUSPENDED))

    private fun usageOf(
        ownerType: Vm.OwnerType,
        ownerId: String,
    ): VmUsage {
        val sum = vmRepository.sumSpecByOwner(ownerType, ownerId, QUOTA_STATUSES)
        return VmUsage(vcpu = sum.vcpu.toInt(), ramGib = sum.ramGb.toInt(), ssdGib = sum.ssdGb.toInt())
    }

    private companion object {
        /**
         * 자원을 잡고 있는 상태만 센다. 실패하거나 지워진 VM은 한도를 쓰지 않는다.
         * 삭제 중인 VM은 삭제가 끝날 때까지 센다(Contracts-V2 `policies/quota.md`). 실패 뒤 삭제 중인 VM은 repository가 뺀다
         */
        val QUOTA_STATUSES = setOf(VmStatus.CREATING, VmStatus.ACTIVE, VmStatus.SUSPENDED, VmStatus.DELETING)
    }
}
