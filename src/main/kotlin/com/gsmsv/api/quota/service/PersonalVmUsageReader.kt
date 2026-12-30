package com.gsmsv.api.quota.service

/** 개인 VM 할당량 합계 조회 포트. 구현은 VM 도메인에 있다. VM 생성·사양 변경의 한도 검사와 같은 값을 준다. */
interface PersonalVmUsageReader {
    fun allocated(userId: String): VmAllocation
}

/** VM 사양 합계. RAM·SSD는 GiB다 */
data class VmAllocation(
    val vcpu: Int,
    val ramGib: Int,
    val ssdGib: Int,
)
