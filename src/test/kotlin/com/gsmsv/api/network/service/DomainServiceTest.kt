package com.gsmsv.api.network.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.infra.network.FakeNetworkInfraClient
import com.gsmsv.api.infra.network.HttpsRoute
import com.gsmsv.api.network.config.HttpsDomainProperties
import com.gsmsv.api.network.domain.HttpsDomain
import com.gsmsv.api.network.domain.SyncStatus
import com.gsmsv.api.network.repository.HttpsDomainRepository
import com.gsmsv.api.network.repository.HttpsRouteLock
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.service.VmService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DomainServiceTest {
    private val domainRepository = mockk<HttpsDomainRepository>()
    private val routeLock = mockk<HttpsRouteLock>(relaxed = true)
    private val vmService = mockk<VmService>()
    private val infraClient = FakeNetworkInfraClient()
    private val service =
        DomainService(domainRepository, routeLock, vmService, infraClient, HttpsDomainProperties(baseDomain = "example.com"))

    @Test
    fun `목록은 VM의 도메인과 VM당 한도를 돌려준다`() {
        val vm = activeVm()
        every { domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } returns
            listOf(HttpsDomain("domain-4k8m2q9t", vm.id, "my-app", 8080))

        val response = service.list(vm)

        assertEquals(2, response.limits.perVm)
        val item = response.items.single()
        assertEquals("domain-4k8m2q9t", item.id)
        assertEquals("https://my-app.example.com", item.url)
        assertEquals(8080, item.internalPort)
        assertEquals("pending", item.syncStatus)
    }

    @Test
    fun `연결하면 레코드를 저장하고 활성 도메인 전체를 한 번에 반영한다`() {
        val vm = activeVm()
        val other = HttpsDomain("domain-7m3k9p2x", OTHER_VM, "other", 3000)
        val saved = slot<HttpsDomain>()
        every { domainRepository.countByVmId(vm.id) } returns 0
        every { domainRepository.existsBySubdomain("my-app") } returns false
        every { domainRepository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } answers { listOf(other, saved.captured) }
        every { vmService.internalIpsOf(setOf(OTHER_VM, vm.id)) } returns mapOf(OTHER_VM to "192.0.2.30", vm.id to VM_IP)

        val response = service.create(vm, "my-app", 8080)

        verify { routeLock.lock() }
        assertEquals("https://my-app.example.com", response.url)
        assertEquals("synced", response.syncStatus)
        assertTrue(response.id.matches(Regex("^domain-[0-9a-hjkmnp-tv-z]{8}$")))
        assertEquals(1, infraClient.routeSyncCalls.size)
        assertEquals(
            listOf(
                HttpsRoute("domain-7m3k9p2x", "other.example.com", "192.0.2.30:3000"),
                HttpsRoute(response.id, "my-app.example.com", "$VM_IP:8080"),
            ),
            infraClient.currentRoutes(),
        )
        assertEquals(SyncStatus.SYNCED, other.syncStatus)
    }

    @Test
    fun `지워졌거나 내부 IP가 없는 VM의 도메인은 라우트에서 뺀다`() {
        val vm = activeVm()
        val orphan = HttpsDomain("domain-7m3k9p2x", OTHER_VM, "orphan", 3000)
        val saved = slot<HttpsDomain>()
        every { domainRepository.countByVmId(vm.id) } returns 0
        every { domainRepository.existsBySubdomain("my-app") } returns false
        every { domainRepository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } answers { listOf(orphan, saved.captured) }
        every { vmService.internalIpsOf(any()) } returns mapOf(vm.id to VM_IP)

        service.create(vm, "my-app", 8080)

        assertEquals(listOf("my-app.example.com"), infraClient.currentRoutes().map { it.host })
        assertEquals(SyncStatus.PENDING, orphan.syncStatus)
    }

    @Test
    fun `라우트에서 빠진 도메인은 synced였어도 pending으로 바꾼다`() {
        // 삭제를 시작해 활성 목록에서 빠진 VM의 도메인
        val deleting = HttpsDomain("domain-7m3k9p2x", OTHER_VM, "old-app", 3000).also { it.markSynced() }
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } returns listOf(deleting)
        every { vmService.internalIpsOf(any()) } returns emptyMap()

        service.resyncRoutes()

        assertTrue(infraClient.currentRoutes().isEmpty())
        assertEquals(SyncStatus.PENDING, deleting.syncStatus)
    }

    @Test
    fun `계약의 예약어 18개는 모두 400 VALIDATION_FAILED다`() {
        for (name in RESERVED_NAMES) {
            val error = assertThrows<BusinessException> { service.create(activeVm(), name, 8080) }

            assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode, name)
        }
        assertTrue(infraClient.routeSyncCalls.isEmpty())
    }

    @Test
    fun `내부 IP가 없는 VM이면 409 VM_NO_INTERNAL_IP다`() {
        val error = assertThrows<BusinessException> { service.create(vm(), "my-app", 8080) }

        assertEquals(ErrorCode.VM_NO_INTERNAL_IP, error.errorCode)
    }

    @Test
    fun `VM당 2개를 넘으면 422 QUOTA_EXCEEDED이고 한도와 쓰는 개수를 알려 준다`() {
        val vm = activeVm()
        every { domainRepository.countByVmId(vm.id) } returns 2

        val error = assertThrows<BusinessException> { service.create(vm, "my-app", 8080) }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
        assertEquals(mapOf("limit" to 2, "used" to 2), error.details)
        verify(exactly = 0) { domainRepository.saveAndFlush(any()) }
    }

    @Test
    fun `이미 쓰는 서브도메인이면 409 ALREADY_EXISTS다`() {
        val vm = activeVm()
        every { domainRepository.countByVmId(vm.id) } returns 0
        every { domainRepository.existsBySubdomain("my-app") } returns true

        val error = assertThrows<BusinessException> { service.create(vm, "my-app", 8080) }

        assertEquals(ErrorCode.ALREADY_EXISTS, error.errorCode)
    }

    @Test
    fun `저장하다 유니크 제약에 걸리면 409 ALREADY_EXISTS다`() {
        val vm = activeVm()
        every { domainRepository.countByVmId(vm.id) } returns 0
        every { domainRepository.existsBySubdomain("my-app") } returns false
        every { domainRepository.saveAndFlush(any()) } throws DataIntegrityViolationException("duplicate")

        val error = assertThrows<BusinessException> { service.create(vm, "my-app", 8080) }

        assertEquals(ErrorCode.ALREADY_EXISTS, error.errorCode)
        assertTrue(infraClient.routeSyncCalls.isEmpty())
    }

    @Test
    fun `게이트웨이 반영에 실패하면 예외를 그대로 던져 트랜잭션을 되돌린다`() {
        val vm = activeVm()
        val saved = slot<HttpsDomain>()
        every { domainRepository.countByVmId(vm.id) } returns 0
        every { domainRepository.existsBySubdomain("my-app") } returns false
        every { domainRepository.saveAndFlush(capture(saved)) } answers { saved.captured }
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } answers { listOf(saved.captured) }
        every { vmService.internalIpsOf(any()) } returns mapOf(vm.id to VM_IP)
        infraClient.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))

        val error = assertThrows<BusinessException> { service.create(vm, "my-app", 8080) }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, error.errorCode)
        assertEquals(SyncStatus.PENDING, saved.captured.syncStatus)
    }

    @Test
    fun `수정하면 id는 그대로 두고 바뀐 서브도메인과 포트로 라우트 전체를 다시 반영한다`() {
        val vm = activeVm()
        val domain = HttpsDomain(DOMAIN_ID, vm.id, "my-app", 8080).also { it.markSynced() }
        every { domainRepository.existsBySubdomain("new-app") } returns false
        every { domainRepository.saveAndFlush(domain) } returns domain
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } returns listOf(domain)
        every { vmService.internalIpsOf(setOf(vm.id)) } returns mapOf(vm.id to VM_IP)

        val response = service.update(domain, "new-app", 3000)

        verify { routeLock.lock() }
        assertEquals(DOMAIN_ID, response.id)
        assertEquals("https://new-app.example.com", response.url)
        assertEquals(3000, response.internalPort)
        assertEquals("synced", response.syncStatus)
        assertEquals(listOf(HttpsRoute(DOMAIN_ID, "new-app.example.com", "$VM_IP:3000")), infraClient.currentRoutes())
    }

    @Test
    fun `포트만 보내면 서브도메인은 그대로 두고 겹침 검사도 하지 않는다`() {
        val vm = activeVm()
        val domain = HttpsDomain(DOMAIN_ID, vm.id, "my-app", 8080)
        every { domainRepository.saveAndFlush(domain) } returns domain
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } returns listOf(domain)
        every { vmService.internalIpsOf(any()) } returns mapOf(vm.id to VM_IP)

        val response = service.update(domain, null, 3000)

        assertEquals("https://my-app.example.com", response.url)
        assertEquals(3000, response.internalPort)
        verify(exactly = 0) { domainRepository.existsBySubdomain(any()) }
    }

    @Test
    fun `자기 서브도메인을 그대로 보내면 겹침이 아니고 바뀐 게 없으면 반영하지 않는다`() {
        val domain = HttpsDomain(DOMAIN_ID, VM_ID, "my-app", 8080).also { it.markSynced() }

        val response = service.update(domain, "my-app", 8080)

        assertEquals("synced", response.syncStatus)
        assertTrue(infraClient.routeSyncCalls.isEmpty())
        verify(exactly = 0) { domainRepository.existsBySubdomain(any()) }
        verify(exactly = 0) { domainRepository.saveAndFlush(any<HttpsDomain>()) }
    }

    @Test
    fun `다른 도메인이 쓰는 서브도메인으로 바꾸면 409 ALREADY_EXISTS다`() {
        val domain = HttpsDomain(DOMAIN_ID, VM_ID, "my-app", 8080)
        every { domainRepository.existsBySubdomain("taken") } returns true

        val error = assertThrows<BusinessException> { service.update(domain, "taken", null) }

        assertEquals(ErrorCode.ALREADY_EXISTS, error.errorCode)
        assertEquals("my-app", domain.subdomain)
    }

    @Test
    fun `수정을 저장하다 유니크 제약에 걸리면 409 ALREADY_EXISTS다`() {
        val domain = HttpsDomain(DOMAIN_ID, VM_ID, "my-app", 8080)
        every { domainRepository.existsBySubdomain("racing") } returns false
        every { domainRepository.saveAndFlush(domain) } throws DataIntegrityViolationException("duplicate")

        val error = assertThrows<BusinessException> { service.update(domain, "racing", null) }

        assertEquals(ErrorCode.ALREADY_EXISTS, error.errorCode)
    }

    @Test
    fun `바꿀 칸이 하나도 없으면 잠그기 전에 칸 이름 없이 400 VALIDATION_FAILED다`() {
        val error = assertThrows<BusinessException> { service.update(HttpsDomain(DOMAIN_ID, VM_ID, "my-app", 8080), null, null) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        assertEquals(mapOf("fields" to listOf(FieldErrorDetail(null, "적어도 한 칸은 보내야 합니다."))), error.details)
        verify(exactly = 0) { routeLock.lock() }
        assertTrue(infraClient.routeSyncCalls.isEmpty())
    }

    @Test
    fun `예약어로 바꾸면 잠그기 전에 400 VALIDATION_FAILED다`() {
        val error = assertThrows<BusinessException> { service.update(HttpsDomain(DOMAIN_ID, VM_ID, "my-app", 8080), "admin", null) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        verify(exactly = 0) { routeLock.lock() }
    }

    @Test
    fun `쓰던 이름이 예약어여도 그대로 보내며 포트를 바꿀 수 있다`() {
        val vm = activeVm()
        val domain = HttpsDomain(DOMAIN_ID, vm.id, "auth", 8080)
        every { domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id) } returns listOf(domain)
        every { domainRepository.saveAndFlush(domain) } returns domain
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } returns listOf(domain)
        every { vmService.internalIpsOf(any()) } returns mapOf(vm.id to VM_IP)

        val response = service.update(domain, "auth", 3000)

        assertEquals("https://auth.example.com", response.url)
        assertEquals(3000, response.internalPort)
    }

    @Test
    fun `삭제하면 레코드를 지우고 남은 도메인만으로 라우트를 교체해 지운 라우트가 남지 않는다`() {
        val vm = activeVm()
        val removed = HttpsDomain(DOMAIN_ID, vm.id, "my-app", 8080)
        val other = HttpsDomain("domain-7m3k9p2x", OTHER_VM, "other", 3000)
        every { domainRepository.delete(removed) } returns Unit
        every { domainRepository.flush() } returns Unit
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } returns listOf(other)
        every { vmService.internalIpsOf(setOf(OTHER_VM)) } returns mapOf(OTHER_VM to "192.0.2.30")

        service.delete(removed)

        verify { routeLock.lock() }
        verify { domainRepository.delete(removed) }
        assertEquals(listOf(HttpsRoute("domain-7m3k9p2x", "other.example.com", "192.0.2.30:3000")), infraClient.currentRoutes())
    }

    @Test
    fun `삭제 반영에 실패하면 예외를 그대로 던져 삭제를 되돌린다`() {
        val removed = HttpsDomain(DOMAIN_ID, VM_ID, "my-app", 8080)
        every { domainRepository.delete(removed) } returns Unit
        every { domainRepository.flush() } returns Unit
        every { domainRepository.findAllByOrderByCreatedAtAscIdAsc() } returns emptyList()
        every { vmService.internalIpsOf(any()) } returns emptyMap()
        infraClient.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))

        val error = assertThrows<BusinessException> { service.delete(removed) }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, error.errorCode)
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
        const val OTHER_VM = "vm-a2b3c4d5e6f7"
        const val DOMAIN_ID = "domain-4k8m2q9t"
        const val VM_ID = "vm-k3m9x2p7q4ta"
        val RESERVED_NAMES =
            listOf(
                "admin",
                "api",
                "www",
                "status",
                "app",
                "mail",
                "ftp",
                "gsmsv",
                "login",
                "auth",
                "official",
                "support",
                "help",
                "docs",
                "console",
                "account",
                "signin",
                "signup",
            )
    }
}
