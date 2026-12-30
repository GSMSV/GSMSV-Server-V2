package com.gsmsv.api.vm.service

import com.gsmsv.api.quota.service.PersonalVmUsageReader
import com.gsmsv.api.quota.service.VmAllocation
import org.springframework.stereotype.Component

/** 내 한도(4.2)의 개인 VM 사용량을 저장된 VM 사양 합계로 채운다. [VmQuotaGuard]와 같은 값을 써야 생성 화면의 최대값이 거부되지 않는다. */
@Component
class VmPersonalUsageReader(
    private val vmService: VmService,
) : PersonalVmUsageReader {
    override fun allocated(userId: String): VmAllocation {
        val usage = vmService.personalUsage(userId)
        return VmAllocation(vcpu = usage.vcpu, ramGib = usage.ramGib, ssdGib = usage.ssdGib)
    }
}
