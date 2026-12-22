package com.gsmsv.api.vm.service

import com.gsmsv.api.quota.service.VmAllocation
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class VmPersonalUsageReaderTest {
    private val vmService = mockk<VmService>()

    @Test
    fun `개인 VM 사용량은 저장된 VM 사양 합계로 채운다`() {
        every { vmService.personalUsage("user-a1b2c3d4e5f6") } returns VmUsage(vcpu = 3, ramGib = 7, ssdGib = 25)

        val allocation = VmPersonalUsageReader(vmService).allocated("user-a1b2c3d4e5f6")

        assertEquals(VmAllocation(vcpu = 3, ramGib = 7, ssdGib = 25), allocation)
    }
}
