package com.gsmsv.api.vm.repository

import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

/** id 조회는 [com.gsmsv.api.vm.service.VmResourceReader] 밖에서 부르지 않는다 (22번 규칙). */
interface VmRepository : JpaRepository<Vm, String> {
    fun findByIdAndDeletedAtIsNull(id: String): Vm?

    fun findAllByDeletedAtIsNull(): List<Vm>

    /** 만료 스케줄러가 처리할 VM을 고를 때만 쓴다. id로 찾는 길이 아니다 */
    fun findAllByStatusInAndExpiresAtLessThanEqualAndDeletedAtIsNull(
        statuses: Collection<VmStatus>,
        dueBefore: Instant,
    ): List<Vm>

    fun findAllByOwnerTypeAndOwnerIdInAndDeletedAtIsNull(
        ownerType: Vm.OwnerType,
        ownerIds: Collection<String>,
    ): List<Vm>

    /**
     * 소유자가 쓰는 사양 합계. 목록이 아니라 합계만 읽는다.
     * 끝나지 않은 사양 변경이 있으면 지금 값과 목표 값 중 큰 쪽을 센다 (줄이는 변경은 끝날 때까지 지금 값을 센다).
     * 만들지 못했던 VM은 상태와 관계없이 세지 않는다 (실패 뒤 삭제 중인 VM)
     */
    @Query(
        """
        select new com.gsmsv.api.vm.repository.VmSpecSum(
            coalesce(sum(case when v.pendingVcpu > v.vcpu then v.pendingVcpu else v.vcpu end), 0),
            coalesce(sum(case when v.pendingRamGb > v.ramGb then v.pendingRamGb else v.ramGb end), 0),
            coalesce(sum(case when v.pendingSsdGb > v.ssdGb then v.pendingSsdGb else v.ssdGb end), 0))
        from Vm v
        where v.ownerType = :ownerType and v.ownerId = :ownerId and v.status in :statuses and v.creationFailed = false
        """,
    )
    fun sumSpecByOwner(
        @Param("ownerType") ownerType: Vm.OwnerType,
        @Param("ownerId") ownerId: String,
        @Param("statuses") statuses: Collection<VmStatus>,
    ): VmSpecSum

    /**
     * 노드별 할당 합계. [sumSpecByOwner]와 같은 기준으로 센다 (끝나지 않은 사양 변경은 지금 값과 목표 값 중 큰 쪽,
     * 만들지 못했던 VM은 빼고). 노드를 모르는 VM(v1에서 옮겨 온 VM)은 빠진다
     */
    @Query(
        """
        select new com.gsmsv.api.vm.repository.VmNodeSpecSum(
            v.node,
            coalesce(sum(case when v.pendingVcpu > v.vcpu then v.pendingVcpu else v.vcpu end), 0),
            coalesce(sum(case when v.pendingRamGb > v.ramGb then v.pendingRamGb else v.ramGb end), 0),
            coalesce(sum(case when v.pendingSsdGb > v.ssdGb then v.pendingSsdGb else v.ssdGb end), 0))
        from Vm v
        where v.node is not null and v.status in :statuses and v.creationFailed = false
        group by v.node
        """,
    )
    fun sumAllocatedByNode(
        @Param("statuses") statuses: Collection<VmStatus>,
    ): List<VmNodeSpecSum>

    /** 새 VM의 번호를 고를 때 쓴다. 지워지지 않은 VM의 번호만 읽는다 */
    @Query("select v.vmid from Vm v where v.deletedAt is null and v.vmid is not null")
    fun findUsedVmids(): List<Int>

    /** 새 VM의 내부 IP를 고를 때 쓴다. 지워지지 않은 VM의 내부 IP만 읽는다 */
    @Query("select v.internalIp from Vm v where v.deletedAt is null and v.internalIp is not null")
    fun findUsedInternalIps(): List<String>

    /** 노드별로 [statuses] 상태인 VM의 사양 합계. 아직 Proxmox 집계에 잡히지 않았을 수 있는 VM을 노드 여유에서 뺄 때 쓴다 */
    @Query(
        """
        select new com.gsmsv.api.vm.repository.VmNodeSpecSum(
            v.node, coalesce(sum(v.vcpu), 0), coalesce(sum(v.ramGb), 0), coalesce(sum(v.ssdGb), 0))
        from Vm v
        where v.node is not null and v.status in :statuses
        group by v.node
        """,
    )
    fun sumSpecByNode(
        @Param("statuses") statuses: Collection<VmStatus>,
    ): List<VmNodeSpecSum>

    /**
     * 노드별로 접수했지만 끝나지 않은 사양 변경이 늘리는 양의 합계. 아직 Proxmox 설정에 없을 수 있어 노드 여유에서 뺀다.
     * 줄이는 자원은 끝날 때까지 지금 값을 쓰므로 0으로 센다
     */
    @Query(
        """
        select new com.gsmsv.api.vm.repository.VmNodeSpecSum(
            v.node,
            coalesce(sum(case when v.pendingVcpu > v.vcpu then v.pendingVcpu - v.vcpu else 0 end), 0),
            coalesce(sum(case when v.pendingRamGb > v.ramGb then v.pendingRamGb - v.ramGb else 0 end), 0),
            coalesce(sum(case when v.pendingSsdGb > v.ssdGb then v.pendingSsdGb - v.ssdGb else 0 end), 0))
        from Vm v
        where v.node is not null and v.deletedAt is null and v.pendingVcpu is not null
        group by v.node
        """,
    )
    fun sumPendingIncreaseByNode(): List<VmNodeSpecSum>

    /** 네트워크 상태를 다시 보낼 VM을 고를 때만 쓴다. 자원 객체가 아니라 id만 읽는다. 같은 순서로 보내도록 만든 순서로 준다 */
    @Query(
        """
        select v.id from Vm v
        where v.status in :statuses and v.deletedAt is null and v.internalIp is not null
        order by v.createdAt, v.id
        """,
    )
    fun findNetworkVmIds(
        @Param("statuses") statuses: Collection<VmStatus>,
    ): List<String>

    /** 선언형 네트워크 상태를 만들 때 쓴다. 자원 객체가 아니라 id와 내부 IP만 읽는다 */
    @Query(
        """
        select new com.gsmsv.api.vm.repository.VmInternalIp(v.id, v.internalIp)
        from Vm v
        where v.id in :ids and v.deletedAt is null and v.internalIp is not null and v.status not in :excluded
        """,
    )
    fun findInternalIps(
        @Param("ids") ids: Collection<String>,
        @Param("excluded") excluded: Collection<VmStatus>,
    ): List<VmInternalIp>
}

data class VmInternalIp(
    val vmId: String,
    val internalIp: String,
)

data class VmSpecSum(
    val vcpu: Long,
    val ramGb: Long,
    val ssdGb: Long,
)

data class VmNodeSpecSum(
    val node: String,
    val vcpu: Long,
    val ramGb: Long,
    val ssdGb: Long,
)
