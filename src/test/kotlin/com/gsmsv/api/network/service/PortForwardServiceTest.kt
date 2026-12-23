package com.gsmsv.api.network.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.network.FakeNetworkInfraClient
import com.gsmsv.api.infra.network.PortProtocol
import com.gsmsv.api.infra.network.VmPortRule
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.domain.SyncStatus
import com.gsmsv.api.network.repository.NetworkSyncLock
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.service.VmService
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import java.sql.SQLException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortForwardServiceTest {
    private val repository = mockk<PortForwardRepository>()
    private val vmService = mockk<VmService>()
    private val lock = mockk<NetworkSyncLock>()
    private val infraClient = FakeNetworkInfraClient()
    private val properties = PortForwardProperties(publicHost = "vm.example.com", customPortMin = 40000, customPortMax = 40009)
    private val defaultPortPolicy = mockk<DefaultPortPolicy>()
    private val service = service(properties)

    private fun service(properties: PortForwardProperties) =
        PortForwardService(PortForwardStore(repository, vmService, properties, defaultPortPolicy), lock, infraClient, properties)

    private fun serviceWith(excludedPorts: Set<Int>) = service(properties.copy(excludedPorts = excludedPorts))

    // 삭제·복원 테스트에서 DB 대신 쓰는 VM의 포트 행
    private val rows = mutableListOf<PortForward>()

    @BeforeEach
    fun setUp() {
        every { lock.withPorts<Any?>(any(), any()) } answers { secondArg<() -> Any?>().invoke() }
        every { vmService.internalIpsOf(any()) } answers { firstArg<Collection<String>>().associateWith { VM_IP } }
        every { repository.deleteAllById(any()) } just Runs
    }

    @Test
    fun `목록은 기본·커스텀 포트와 접속 주소, 커스텀 한도를 돌려준다`() {
        val vm = activeVm()
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } returns
            listOf(
                PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22),
                PortForward.createCustom("port-7m3k9p2x", vm.id, 40001, 8080, PortForwardProtocol.UDP, "203.0.113.0/24", "개발용"),
            )

        val response = service.list(vm)

        assertEquals("vm.example.com", response.publicHost)
        assertEquals(30, response.limits.custom)
        val (ssh, custom) = response.items
        assertEquals("ssh", ssh.kind)
        assertEquals("tcp", ssh.protocol)
        assertNull(ssh.allowedSource)
        assertEquals("custom", custom.kind)
        assertEquals(40001, custom.externalPort)
        assertEquals(8080, custom.internalPort)
        assertEquals("udp", custom.protocol)
        assertEquals("203.0.113.0/24", custom.allowedSource)
        assertEquals("개발용", custom.description)
    }

    @Test
    fun `추가하면 커스텀 범위의 빈 외부 포트를 선점하고 VM의 포트 집합 전체를 반영한다`() {
        val vm = activeVm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        val saved = slot<PortForward>()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(any()) } returns emptyList()
        every { repository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } answers { listOf(ssh, saved.captured) }

        val response = service.create(vm, 8080, PortForwardProtocol.TCP, "203.0.113.5", "개발용")

        verify { lock.withPorts<Any?>(vm.id, any()) }
        assertTrue(response.id.matches(Regex("^port-[0-9a-hjkmnp-tv-z]{8}$")))
        assertTrue(response.externalPort in 40000..40009)
        assertEquals(8080, response.internalPort)
        assertEquals("tcp", response.protocol)
        assertEquals("synced", response.syncStatus)
        assertEquals(PortForwardKind.CUSTOM, saved.captured.kind)
        assertEquals(
            listOf(
                VmPortRule("port-5q8w3n7z", 20022, 22, PortProtocol.TCP, null),
                VmPortRule(response.id, response.externalPort, 8080, PortProtocol.TCP, "203.0.113.5"),
            ),
            infraClient.currentPorts(vm.id),
        )
        assertEquals(VM_IP, infraClient.portSyncCalls.single().internalIp)
        assertEquals(SyncStatus.SYNCED, ssh.syncStatus)
    }

    @Test
    fun `이미 쓰는 외부 포트는 고르지 않는다`() {
        val vm = activeVm()
        val saved = slot<PortForward>()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        // 40007만 비어 있다
        every { repository.findUsedExternalPorts(any()) } answers { firstArg<Collection<Int>>().filter { it != 40007 } }
        every { repository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } answers { listOf(saved.captured) }

        val response = service.create(vm, 8080, PortForwardProtocol.TCP, null, null)

        assertEquals(40007, response.externalPort)
    }

    @Test
    fun `제외 포트는 후보에서 빼고 고르지 않는다`() {
        val vm = activeVm()
        // 범위에서 40005만 남기고 모두 제외한다
        val service = serviceWith(excludedPorts = (40000..40009).toSet() - 40005)
        val saved = slot<PortForward>()
        val candidates = slot<Collection<Int>>()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(capture(candidates)) } returns emptyList()
        every { repository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } answers { listOf(saved.captured) }

        val response = service.create(vm, 8080, PortForwardProtocol.TCP, null, null)

        assertEquals(40005, response.externalPort)
        assertEquals(listOf(40005), candidates.captured.toList())
    }

    @Test
    fun `범위가 모두 제외 포트면 DB를 보지 않고 503 NO_FREE_PORT다`() {
        val vm = activeVm()
        val service = serviceWith(excludedPorts = (40000..40009).toSet())
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0

        val error = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.NO_FREE_PORT, error.errorCode)
        verify(exactly = 0) { repository.findUsedExternalPorts(any()) }
        verify(exactly = 0) { repository.saveAndFlush(any()) }
    }

    @Test
    fun `100번 뽑은 후보가 모두 쓰는 번호면 503 NO_FREE_PORT다`() {
        val vm = activeVm()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(any()) } answers { firstArg<Collection<Int>>().toList() }

        val error = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.NO_FREE_PORT, error.errorCode)
        verify(exactly = 0) { repository.saveAndFlush(any()) }
        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    @Test
    fun `커스텀 포트가 한도만큼 있으면 422 QUOTA_EXCEEDED와 한도·사용 개수를 준다`() {
        val vm = activeVm()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 30

        val error = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
        assertEquals(mapOf("limit" to 30, "used" to 30), error.details)
        verify(exactly = 0) { repository.saveAndFlush(any()) }
    }

    @Test
    fun `내부 IP가 없는 VM이면 409 VM_NO_INTERNAL_IP다`() {
        val error = assertThrows<BusinessException> { service.create(vm(), 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.VM_NO_INTERNAL_IP, error.errorCode)
        verify(exactly = 0) { lock.withPorts<Any?>(any(), any()) }
    }

    @Test
    fun `삭제 중인 VM이면 409 CONFLICT다`() {
        val vm = activeVm().apply { startDeleting() }

        val error = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
        verify(exactly = 0) { lock.withPorts<Any?>(any(), any()) }
    }

    @Test
    fun `다른 요청이 같은 외부 포트를 먼저 잡으면 409 CONFLICT다`() {
        val vm = activeVm()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(any()) } returns emptyList()
        every { repository.saveAndFlush(any<PortForward>()) } throws
            DataIntegrityViolationException(
                "insert",
                SQLException("duplicate key value violates unique constraint \"uq_port_forwards_external_port\""),
            )

        val error = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    @Test
    fun `외부 포트 충돌이 아닌 제약 위반은 그대로 던진다`() {
        val vm = activeVm()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(any()) } returns emptyList()
        every { repository.saveAndFlush(any<PortForward>()) } throws
            DataIntegrityViolationException("insert", SQLException("violates foreign key constraint \"port_forwards_vm_id_fkey\""))

        assertThrows<DataIntegrityViolationException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }
    }

    @Test
    fun `게이트웨이 반영에 실패하면 저장한 포트만 지우고 예외를 그대로 던진다`() {
        val vm = activeVm()
        val saved = slot<PortForward>()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(any()) } returns emptyList()
        every { repository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } answers { listOf(saved.captured) }
        infraClient.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))

        val error = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, error.errorCode)
        assertEquals(SyncStatus.PENDING, saved.captured.syncStatus)
        verify { repository.deleteAllById(listOf(saved.captured.id)) }
    }

    @Test
    fun `되돌리기까지 실패해도 반영 실패 오류를 가리지 않는다`() {
        val vm = activeVm()
        useRows()
        allocateFrom(20000)
        every { repository.deleteAllById(any()) } throws IllegalStateException("DB 오류")
        infraClient.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE))

        val error = assertThrows<BusinessException> { service.restoreDefaults(vm) }

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, error.errorCode)
        assertTrue(error.suppressed.single() is IllegalStateException)
    }

    @Test
    fun `차례를 기다리는 사이 VM 삭제가 시작됐으면 저장하지 않고 409 CONFLICT다`() {
        val vm = activeVm()
        useRows()
        every { vmService.internalIpsOf(any()) } returns emptyMap()

        val create = assertThrows<BusinessException> { service.create(vm, 8080, PortForwardProtocol.TCP, null, null) }
        val restore = assertThrows<BusinessException> { service.restoreDefaults(vm) }

        assertEquals(ErrorCode.CONFLICT, create.errorCode)
        assertEquals(ErrorCode.CONFLICT, restore.errorCode)
        verify(exactly = 0) { repository.saveAndFlush(any()) }
        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    @Test
    fun `반영 상태를 적지 못해도 이미 반영됐으므로 성공으로 답한다`() {
        val vm = activeVm()
        val saved = slot<PortForward>()
        every { repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM) } returns 0
        every { repository.findUsedExternalPorts(any()) } returns emptyList()
        every { repository.saveAndFlush(capture(saved)) } answers { saved.captured }
        // 저장할 때는 읽히고, 반영한 뒤 상태를 적을 때는 실패한다
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } answers { listOf(saved.captured) } andThenThrows
            IllegalStateException("DB 오류")

        val response = service.create(vm, 8080, PortForwardProtocol.TCP, null, null)

        assertEquals("synced", response.syncStatus)
        verify(exactly = 0) { repository.deleteAllById(any()) }
    }

    @Test
    fun `포트를 지우면 레코드를 지우고 남은 포트 집합 전체를 반영한다`() {
        val vm = activeVm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        val custom = PortForward.createCustom("port-7m3k9p2x", vm.id, 40001, 8080, PortForwardProtocol.UDP, null, null)
        useRows(ssh, custom)

        service.delete(vm, custom)

        verify { lock.withPorts<Any?>(vm.id, any()) }
        assertEquals(listOf(ssh), rows)
        assertEquals(listOf(VmPortRule("port-5q8w3n7z", 20022, 22, PortProtocol.TCP, null)), infraClient.currentPorts(vm.id))
        assertEquals(SyncStatus.SYNCED, ssh.syncStatus)
    }

    @Test
    fun `기본 포트도 지울 수 있고 마지막 포트를 지우면 빈 집합을 보낸다`() {
        val vm = activeVm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        useRows(ssh)

        service.delete(vm, ssh)

        assertTrue(rows.isEmpty())
        assertEquals(emptyList(), infraClient.portSyncCalls.single().ports)
    }

    @Test
    fun `삭제 반영에 실패하면 레코드를 지우지 않고 예외를 그대로 던진다`() {
        val vm = activeVm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        useRows(ssh)
        infraClient.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))

        val e = assertThrows<BusinessException> { service.delete(vm, ssh) }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, e.errorCode)
        assertEquals(listOf(ssh), rows)
    }

    @Test
    fun `내부 IP가 없는 VM의 포트는 레코드만 지운다`() {
        val vm = vm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        useRows(ssh)
        // 내부 IP가 없거나 삭제 중인 VM은 보낼 대상에서 빠진다
        every { vmService.internalIpsOf(any()) } returns emptyMap()

        service.delete(vm, ssh)

        assertTrue(rows.isEmpty())
        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    @Test
    fun `삭제 중인 VM의 포트는 회수한 룰이 되살아나지 않게 레코드만 지운다`() {
        val vm = activeVm().apply { startDeleting() }
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        useRows(ssh)
        // 내부 IP가 없거나 삭제 중인 VM은 보낼 대상에서 빠진다
        every { vmService.internalIpsOf(any()) } returns emptyMap()

        service.delete(vm, ssh)

        assertTrue(rows.isEmpty())
        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    @Test
    fun `복원하면 빠진 기본 포트만 다시 만들고 포트 집합 전체를 반영한다`() {
        val vm = activeVm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        val custom = PortForward.createCustom("port-7m3k9p2x", vm.id, 40001, 8080, PortForwardProtocol.TCP, null, null)
        useRows(ssh, custom)
        allocateFrom(20000)

        val response = service.restoreDefaults(vm)

        verify { defaultPortPolicy.allocate(vm, listOf(PortForwardKind.HTTP, PortForwardKind.SVC)) }
        assertEquals(2, response.restored)
        assertEquals(listOf("http", "svc"), response.items.map { it.kind })
        assertEquals(listOf(20000, 20001), response.items.map { it.externalPort })
        assertTrue(response.items.all { it.id.matches(Regex("^port-[0-9a-hjkmnp-tv-z]{8}$")) })
        assertEquals(4, infraClient.currentPorts(vm.id).size)
        assertTrue(rows.all { it.syncStatus == SyncStatus.SYNCED })
    }

    @Test
    fun `복원을 두 번 불러도 결과가 같고 두 번째는 0건이다`() {
        val vm = activeVm()
        useRows()
        allocateFrom(20000)

        val first = service.restoreDefaults(vm)
        val portsAfterFirst = infraClient.currentPorts(vm.id)
        val second = service.restoreDefaults(vm)

        assertEquals(3, first.restored)
        assertEquals(listOf("ssh", "http", "svc"), first.items.map { it.kind })
        assertEquals(0, second.restored)
        assertTrue(second.items.isEmpty())
        assertEquals(3, rows.size)
        assertEquals(portsAfterFirst, infraClient.currentPorts(vm.id))
        assertEquals(1, infraClient.portSyncCalls.size)
    }

    @Test
    fun `빠진 기본 포트가 없으면 내부 IP가 없어도 0건으로 끝난다`() {
        val vm = vm()
        useRows(
            PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22),
            PortForward.createDefault("port-6q8w3n7z", vm.id, PortForwardKind.HTTP, 20080, 80),
            PortForward.createDefault("port-7q8w3n7z", vm.id, PortForwardKind.SVC, 20081, 8080),
        )

        val response = service.restoreDefaults(vm)

        assertEquals(0, response.restored)
        verify(exactly = 0) { defaultPortPolicy.allocate(any(), any()) }
    }

    @Test
    fun `복원할 때 내부 IP가 없는 VM이면 409 VM_NO_INTERNAL_IP다`() {
        useRows()

        val e = assertThrows<BusinessException> { service.restoreDefaults(vm()) }

        assertEquals(ErrorCode.VM_NO_INTERNAL_IP, e.errorCode)
    }

    @Test
    fun `복원할 때 삭제 중인 VM이면 409 CONFLICT다`() {
        useRows()

        val e = assertThrows<BusinessException> { service.restoreDefaults(activeVm().apply { startDeleting() }) }

        assertEquals(ErrorCode.CONFLICT, e.errorCode)
    }

    @Test
    fun `계산한 외부 포트를 다른 VM이 먼저 잡으면 409 CONFLICT다`() {
        val vm = activeVm()
        useRows()
        allocateFrom(20000)
        every { repository.saveAllAndFlush(any<List<PortForward>>()) } throws
            DataIntegrityViolationException(
                "insert",
                SQLException("duplicate key value violates unique constraint \"uq_port_forwards_external_port\""),
            )

        val e = assertThrows<BusinessException> { service.restoreDefaults(vm) }

        assertEquals(ErrorCode.CONFLICT, e.errorCode)
        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    @Test
    fun `복원 반영에 실패하면 이번에 만든 포트만 지우고 있던 포트는 남긴다`() {
        val vm = activeVm()
        val ssh = PortForward.createDefault("port-5q8w3n7z", vm.id, PortForwardKind.SSH, 20022, 22)
        useRows(ssh)
        allocateFrom(20000)
        infraClient.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))

        val e = assertThrows<BusinessException> { service.restoreDefaults(vm) }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, e.errorCode)
        assertEquals(listOf(ssh), rows)
    }

    @Test
    fun `회수하면 그 VM의 차례 안에서 빈 집합을 보낸다`() {
        val vm = activeVm().apply { startDeleting() }

        service.reclaimAllOf(vm)

        verify { lock.withPorts<Any?>(vm.id, any()) }
        assertEquals(emptyList(), infraClient.portSyncCalls.single().ports)
    }

    @Test
    fun `내부 IP가 없는 VM은 회수할 포트가 없어 보내지 않는다`() {
        service.reclaimAllOf(vm())

        assertTrue(infraClient.portSyncCalls.isEmpty())
    }

    // repository 대신 [rows]를 읽고 쓴다
    private fun useRows(vararg initial: PortForward) {
        rows.addAll(initial)
        every { repository.findAllByVmIdOrderByCreatedAtAscIdAsc(any()) } answers { rows.toList() }
        every { repository.countByVmIdAndKind(any(), any()) } returns 0
        every { repository.deleteById(any()) } answers { rows.removeIf { it.id == firstArg<String>() } }
        every { repository.deleteAllById(any()) } answers { rows.removeIf { it.id in firstArg<Iterable<String>>() } }
        every { repository.saveAllAndFlush(any<List<PortForward>>()) } answers {
            firstArg<List<PortForward>>().also { rows.addAll(it) }
        }
    }

    // 정책은 부를 때마다 [start]부터 차례로 외부 포트를 준다
    private fun allocateFrom(start: Int) {
        every { defaultPortPolicy.allocate(any(), any()) } answers {
            secondArg<List<PortForwardKind>>().mapIndexed { i, kind -> DefaultPortForward(kind, start + i, 22) }
        }
    }

    private fun activeVm(): Vm = vm().also { it.markActive(VM_IP) }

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

    private companion object {
        const val VM_IP = "192.0.2.23"
    }
}
