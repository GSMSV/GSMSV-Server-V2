package com.gsmsv.api.network.repository

import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

/** 부모 VM은 로더가 통과시킨 뒤에만 넘어온다. VM id 없이 하위 id만으로 찾는 메서드는 두지 않는다 (22번 5.3절) */
interface PortForwardRepository : JpaRepository<PortForward, String> {
    /** 순서를 고정해 같은 상태면 같은 목록·같은 포트 집합이 나간다 */
    fun findAllByVmIdOrderByCreatedAtAscIdAsc(vmId: String): List<PortForward>

    fun countByVmIdAndKind(
        vmId: String,
        kind: PortForwardKind,
    ): Long

    fun deleteAllByVmId(vmId: String)

    /** [candidates] 가운데 이미 쓰는 외부 포트. 빈 포트를 고를 때 후보를 한 번에 거른다 */
    @Query("select p.externalPort from PortForward p where p.externalPort in :candidates")
    fun findUsedExternalPorts(candidates: Collection<Int>): List<Int>
}
