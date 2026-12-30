package com.gsmsv.api.network.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.network.config.DefaultPortForwardProperties
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.vm.domain.Vm
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RangeDefaultPortPolicyTest {
    private val repository = mockk<PortForwardRepository>()
    private val properties = DefaultPortForwardProperties(externalPortMin = 20000, externalPortMax = 20009)
    private val portForwardProperties =
        PortForwardProperties(publicHost = "vm.example.com", customPortMin = 40000, customPortMax = 40009)
    private val policy = RangeDefaultPortPolicy(repository, properties, portForwardProperties)

    @Test
    fun `종류마다 범위 안의 서로 다른 빈 외부 포트와 설정의 내부 포트를 준다`() {
        every { repository.findUsedExternalPorts(any()) } returns emptyList()

        val defaults = policy.allocate(vm(), listOf(PortForwardKind.SSH, PortForwardKind.HTTP, PortForwardKind.SVC))

        assertEquals(listOf(PortForwardKind.SSH, PortForwardKind.HTTP, PortForwardKind.SVC), defaults.map { it.kind })
        assertEquals(listOf(22, 80, 8080), defaults.map { it.internalPort })
        assertTrue(defaults.all { it.externalPort in 20000..20009 })
        assertEquals(3, defaults.map { it.externalPort }.toSet().size)
    }

    @Test
    fun `이미 쓰는 외부 포트는 고르지 않는다`() {
        // 후보는 무작위라, 뽑힌 후보 가운데 마지막 하나만 비워 두어 결과를 고정한다
        val candidates = slot<Collection<Int>>()
        every { repository.findUsedExternalPorts(capture(candidates)) } answers { candidates.captured.toList().dropLast(1) }

        val defaults = policy.allocate(vm(), listOf(PortForwardKind.SSH))

        assertEquals(candidates.captured.last(), defaults.single().externalPort)
    }

    @Test
    fun `빈 외부 포트가 모자라면 409 CONFLICT다`() {
        every { repository.findUsedExternalPorts(any()) } returns (20000..20009).toList()

        val e = assertThrows<BusinessException> { policy.allocate(vm(), listOf(PortForwardKind.SSH)) }

        assertEquals(ErrorCode.CONFLICT, e.errorCode)
    }

    @Test
    fun `제외 포트는 후보에서 빼고 고르지 않는다`() {
        // 범위에서 20003만 남기고 모두 제외한다
        val excluded = (20000..20009).toSet() - 20003
        val policy = RangeDefaultPortPolicy(repository, properties, portForwardProperties.copy(excludedPorts = excluded))
        val candidates = slot<Collection<Int>>()
        every { repository.findUsedExternalPorts(capture(candidates)) } returns emptyList()

        val defaults = policy.allocate(vm(), listOf(PortForwardKind.SSH))

        assertEquals(20003, defaults.single().externalPort)
        assertEquals(listOf(20003), candidates.captured.toList())
    }

    @Test
    fun `범위가 모두 제외 포트면 DB를 보지 않고 409 CONFLICT다`() {
        val policy =
            RangeDefaultPortPolicy(repository, properties, portForwardProperties.copy(excludedPorts = (20000..20009).toSet()))

        val e = assertThrows<BusinessException> { policy.allocate(vm(), listOf(PortForwardKind.SSH)) }

        assertEquals(ErrorCode.CONFLICT, e.errorCode)
        verify(exactly = 0) { repository.findUsedExternalPorts(any()) }
    }

    @Test
    fun `커스텀 종류는 받지 않는다`() {
        assertThrows<IllegalArgumentException> { policy.allocate(vm(), listOf(PortForwardKind.CUSTOM)) }
    }

    private fun vm(): Vm =
        Vm.create(
            id = "vm-k3m9x2p7q4ta",
            name = "테스트 VM",
            purpose = null,
            owner = Owner.User("user-4p8w2k9m1xza"),
            image = "ubuntu-24.04",
            vcpu = 2,
            ramGb = 4,
            ssdGb = 20,
            initialUsername = "ubuntu",
            initialPasswordEncrypted = "encrypted",
            createdBy = "user-4p8w2k9m1xza",
            expiresAt = Instant.parse("2027-01-01T00:00:00Z"),
        )
}
