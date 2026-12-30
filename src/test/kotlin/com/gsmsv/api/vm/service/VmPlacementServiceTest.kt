package com.gsmsv.api.vm.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.node.InfraNodeConfigured
import com.gsmsv.api.infra.node.InfraNodeStatus
import com.gsmsv.api.infra.node.InfraNodeTotal
import com.gsmsv.api.infra.node.NodeInfraClient
import com.gsmsv.api.vm.config.VmAddressRange
import com.gsmsv.api.vm.config.VmPlacementProperties
import com.gsmsv.api.vm.repository.VmNodeSpecSum
import com.gsmsv.api.vm.repository.VmRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VmPlacementServiceTest {
    private val nodeClient = mockk<NodeInfraClient>()
    private val vmRepository = mockk<VmRepository>()
    private val service =
        VmPlacementService(
            nodeClient,
            vmRepository,
            VmPlacementProperties(vmidFirst = 100, vmidLast = 103),
            VmAddressRange("192.0.2.10", "192.0.2.12"),
        )
    private val spec = VmSpecRequest(vcpu = 2, ramGib = 4, ssdGib = 20)

    @BeforeEach
    fun setUp() {
        every { vmRepository.sumSpecByNode(any()) } returns emptyList()
        every { vmRepository.sumPendingIncreaseByNode() } returns emptyList()
        every { vmRepository.findUsedVmids() } returns emptyList()
        every { vmRepository.findUsedInternalIps() } returns emptyList()
    }

    @Test
    fun `들어가는 노드 중 남은 RAM이 가장 큰 노드를 고른다`() {
        every { nodeClient.listNodes(true) } returns
            listOf(node("node-a", memoryMb = 16_384, usedMemoryMb = 8_192), node("node-b", memoryMb = 32_768, usedMemoryMb = 8_192))

        assertEquals("node-b", service.place(spec).node)
        verify { nodeClient.listNodes(true) }
    }

    @Test
    fun `남은 RAM이 같으면 클론 대기 줄이 짧은 노드를 고른다`() {
        every { nodeClient.listNodes(true) } returns listOf(node("node-a", cloneQueue = 3), node("node-b", cloneQueue = 1))

        assertEquals("node-b", service.place(spec).node)
    }

    @Test
    fun `할당 상한으로 여유를 센다 - CPU는 물리 코어의 2배, SSD는 80퍼센트`() {
        // 코어 1개 x 2 = vCPU 2개, SSD 25 x 0.8 = 20 GiB까지 들어간다
        every { nodeClient.listNodes(true) } returns listOf(node("node-a", cores = 1, ssdGb = 25))
        assertEquals("node-a", service.place(spec).node)

        every { nodeClient.listNodes(true) } returns listOf(node("node-a", cores = 1, ssdGb = 24))
        assertEquals(ErrorCode.NO_NODE_CAPACITY, assertThrows<BusinessException> { service.place(spec) }.errorCode)
    }

    @Test
    fun `하이퍼스레딩으로 스레드가 코어보다 많아도 코어의 2배를 넘겨 주지 않는다`() {
        // 코어 1개·스레드 2개. 스레드 기준이면 vCPU 4개까지 들어가지만 상한은 2개다
        every { nodeClient.listNodes(true) } returns listOf(node("node-a", cores = 1))

        assertEquals(
            ErrorCode.NO_NODE_CAPACITY,
            assertThrows<BusinessException> { service.place(spec.copy(vcpu = 3)) }.errorCode,
        )
        assertEquals(
            ErrorCode.NO_NODE_CAPACITY,
            assertThrows<BusinessException> { service.requireCapacity("node-a", VmSpecRequest(3, 0, 0)) }.errorCode,
        )
    }

    @Test
    fun `만드는 중인 VM의 사양도 노드 여유에서 뺀다`() {
        every { nodeClient.listNodes(true) } returns listOf(node("node-a", memoryMb = 8_192))
        every { vmRepository.sumSpecByNode(any()) } returns listOf(VmNodeSpecSum("node-a", 1, 5, 10))

        assertEquals(ErrorCode.NO_NODE_CAPACITY, assertThrows<BusinessException> { service.place(spec) }.errorCode)
    }

    @Test
    fun `접수했지만 끝나지 않은 사양 변경이 늘리는 양도 노드 여유에서 뺀다`() {
        // RAM 8 GiB 중 6 GiB를 이미 쓰고, 다른 VM의 사양 변경이 2 GiB를 더 늘리려고 기다린다
        every { nodeClient.listNodes(true) } returns listOf(node("node-a", memoryMb = 8_192, usedMemoryMb = 6_144))
        every { vmRepository.sumPendingIncreaseByNode() } returns listOf(VmNodeSpecSum("node-a", 0, 2, 0))

        assertEquals(
            ErrorCode.NO_NODE_CAPACITY,
            assertThrows<BusinessException> { service.requireCapacity("node-a", VmSpecRequest(0, 1, 0)) }.errorCode,
        )
    }

    @Test
    fun `사양 변경은 그 VM이 있는 노드에 늘어나는 양이 들어가는지만 본다`() {
        // node-b는 넉넉하지만 VM은 노드를 옮기지 않는다
        every { nodeClient.listNodes(true) } returns
            listOf(node("node-a", memoryMb = 8_192, usedMemoryMb = 6_144), node("node-b", memoryMb = 65_536))

        service.requireCapacity("node-a", VmSpecRequest(vcpu = 0, ramGib = 1, ssdGib = 0))
        assertEquals(
            ErrorCode.NO_NODE_CAPACITY,
            assertThrows<BusinessException> { service.requireCapacity("node-a", VmSpecRequest(0, 4, 0)) }.errorCode,
        )
        assertEquals(
            ErrorCode.NO_NODE_CAPACITY,
            assertThrows<BusinessException> { service.requireCapacity("node-gone", VmSpecRequest(0, 1, 0)) }.errorCode,
        )
    }

    @Test
    fun `사양 변경으로 늘어나는 자원이 없으면 노드 현황을 묻지 않는다`() {
        service.requireCapacity("node-a", VmSpecRequest(0, 0, 0))

        verify(exactly = 0) { nodeClient.listNodes(any()) }
    }

    @Test
    fun `닿지 않거나 값을 모르는 노드는 고르지 않는다`() {
        every { nodeClient.listNodes(true) } returns
            listOf(node("node-a").copy(online = false), node("node-b").copy(total = null))

        assertEquals(ErrorCode.NO_NODE_CAPACITY, assertThrows<BusinessException> { service.place(spec) }.errorCode)
    }

    @Test
    fun `지워지지 않은 VM이 쓰지 않는 가장 작은 VM 번호와 내부 IP를 고른다`() {
        every { nodeClient.listNodes(true) } returns listOf(node("node-a"))
        every { vmRepository.findUsedVmids() } returns listOf(100, 102)
        every { vmRepository.findUsedInternalIps() } returns listOf("192.0.2.10")

        val placement = service.place(spec)

        assertEquals(101, placement.vmid)
        assertEquals("192.0.2.11", placement.internalIp)
    }

    @Test
    fun `번호나 IP를 모두 썼으면 원인을 숨기고 500이다`() {
        every { nodeClient.listNodes(true) } returns listOf(node("node-a"))
        every { vmRepository.findUsedInternalIps() } returns listOf("192.0.2.10", "192.0.2.11", "192.0.2.12")

        assertEquals(ErrorCode.INTERNAL, assertThrows<BusinessException> { service.place(spec) }.errorCode)
    }

    @Test
    fun `IPv4 문자열과 숫자를 오간다`() {
        assertEquals("192.0.2.255", Ipv4.format(Ipv4.toLong("192.0.2.255")))
        assertEquals("198.51.100.0", Ipv4.format(Ipv4.toLong("198.51.99.255") + 1))
        assertThrows<IllegalArgumentException> { Ipv4.toLong("192.0.2.256") }
        assertThrows<IllegalArgumentException> { VmAddressRange("192.0.2.12", "192.0.2.10") }
    }

    @Test
    fun `VM 번호 범위가 뒤집혀 있으면 설정 검증에 걸린다`() {
        assertTrue(VmPlacementProperties(vmidFirst = 100, vmidLast = 100).isVmidRangeValid)
        assertFalse(VmPlacementProperties(vmidFirst = 200, vmidLast = 100).isVmidRangeValid)
    }

    private fun node(
        name: String,
        cores: Int = 16,
        memoryMb: Long = 65_536,
        usedMemoryMb: Long = 0,
        ssdGb: Long = 1_000,
        cloneQueue: Int = 0,
    ) = InfraNodeStatus(
        node = name,
        online = true,
        observedAt = Instant.parse("2026-11-30T00:00:00Z"),
        total = InfraNodeTotal(cpuCores = cores, cpuThreads = cores * 2, memoryMb = memoryMb, ssdGb = ssdGb),
        configured = InfraNodeConfigured(vcpu = 0, memoryMb = usedMemoryMb, ssdGb = 0),
        cloneQueueLength = cloneQueue,
    )
}
