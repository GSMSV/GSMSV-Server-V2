package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.config.QuotaProperties
import com.gsmsv.api.global.config.ResourceQuota
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.InfraVmCreateRequest
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.vm.crypto.Sha512Crypt
import com.gsmsv.api.vm.crypto.VmPasswordCipher
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.dto.CreateVmRequest
import com.gsmsv.api.vm.repository.VmRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VmCommandServiceTest {
    private val vmRepository = mockk<VmRepository>()
    private val createLock = mockk<AdvisoryLock>(relaxed = true)
    private val vmService = mockk<VmService>()
    private val imageService = mockk<VmImageService>()
    private val placementService = mockk<VmPlacementService>()
    private val cipher = VmPasswordCipher("dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q=")
    private val operationService = mockk<OperationService>(relaxed = true)
    private val infraClient = mockk<VmInfraClient>()
    private val service =
        VmCommandService(
            vmRepository,
            createLock,
            VmQuotaGuard(vmService, QuotaProperties(personal = ResourceQuota(4, 8, 30), team = ResourceQuota(8, 16, 60))),
            imageService,
            placementService,
            mockk<ObjectProvider<VmPasswordCipher>> { every { ifAvailable } returns cipher },
            operationService,
            infraClient,
            Clock.fixed(NOW, ZoneOffset.UTC),
        )
    private val user = AuthenticatedUser(USER_ID, Role.USER)
    private val request = CreateVmRequest("  주문 서버  ", "ubuntu-24.04", 2, 4, 20, "  주문 API 운영  ")
    private val saved = slot<Vm>()
    private val infraRequest = slot<InfraVmCreateRequest>()

    @BeforeEach
    fun setUp() {
        every { imageService.find("ubuntu-24.04") } returns VmImage("ubuntu-24.04", "Ubuntu 24.04 LTS", 1, 1, 4)
        every { imageService.find("debian-13") } returns VmImage("debian-13", "Debian 13", 1, 1, 4, initialUser = "debian")
        every { imageService.find("windows") } returns null
        every { vmService.personalUsage(USER_ID) } returns VmUsage(0, 0, 0)
        every { vmService.teamUsage(TEAM_ID) } returns VmUsage(0, 0, 0)
        every { placementService.place(any()) } returns VmPlacement("node-a", 101, "192.0.2.23")
        every { vmRepository.save(capture(saved)) } answers { firstArg() }
        every { operationService.register(OperationType.VM_CREATE, any(), USER_ID) } answers {
            val vm = secondArg<Vm>()
            Operation(OPERATION_ID, OperationType.VM_CREATE, "grn:${vm.owner.id}:${vm.id}", vm.owner, USER_ID, NOW)
        }
        every { infraClient.createVm(capture(infraRequest), OPERATION_ID) } returns InfraJobAccepted("job-1", "queued", 0)
    }

    @Test
    fun `개인 VM을 creating으로 저장하고 operation을 등록한 뒤 Infra에 맡긴다`() {
        val response = service.createPersonalVm(user, request)

        val vm = saved.captured
        assertEquals("주문 서버", vm.name)
        assertEquals("주문 API 운영", vm.purpose)
        assertEquals(Owner.User(USER_ID), vm.owner)
        assertEquals(VmStatus.CREATING, vm.status)
        assertEquals(USER_ID, vm.createdBy)
        assertEquals("node-a", vm.node)
        assertEquals(101, vm.vmid)
        assertEquals("192.0.2.23", vm.internalIp)
        assertEquals(NOW.plus(Duration.ofDays(14)), vm.expiresAt)
        assertEquals("ubuntu", vm.initialUsername)

        assertEquals(OPERATION_ID, response.operation.id)
        assertEquals("vm.create", response.operation.type)
        assertEquals("grn:$USER_ID:${vm.id}", response.resource.grn)
        assertEquals("creating", response.resource.status)

        verifyOrder {
            createLock.lock("vm:create")
            vmService.personalUsage(USER_ID)
            placementService.place(VmSpecRequest(2, 4, 20))
            vmRepository.save(any())
            operationService.register(OperationType.VM_CREATE, any(), USER_ID)
            infraClient.createVm(any(), OPERATION_ID)
            operationService.attachJob(OPERATION_ID, "job-1")
        }
    }

    @Test
    fun `Infra에는 평문이 아니라 저장한 비밀번호의 SHA-512 crypt 해시를 넘긴다`() {
        service.createPersonalVm(user, request)

        val sent = infraRequest.captured
        val plain = cipher.decrypt(saved.captured.initialPasswordEncrypted)
        val hash = sent.cloudInit.passwordHash
        val salt = hash.removePrefix("\$6\$").substringBefore('$')
        assertEquals(Sha512Crypt.hash(plain, salt), hash)
        assertFalse(plain in hash)
        assertEquals("ubuntu", sent.cloudInit.user)
        assertEquals(saved.captured.id, sent.cloudInit.hostname)
        assertEquals(4096, sent.memoryMb)
        assertEquals(20, sent.ssdGb)
        assertEquals("node-a", sent.node)
        assertEquals(101, sent.vmid)
        assertEquals("192.0.2.23", sent.internalIp)
    }

    @Test
    fun `운영체제마다 정한 초기 계정 이름을 쓴다`() {
        service.createPersonalVm(user, request.copy(image = "debian-13"))

        assertEquals("debian", saved.captured.initialUsername)
        assertEquals("debian", infraRequest.captured.cloudInit.user)
    }

    @Test
    fun `이름과 목적은 공백을 뺀 길이로 검사한다`() {
        val error =
            assertThrows<BusinessException> {
                service.createPersonalVm(user, request.copy(name = "가".repeat(41), purpose = "   "))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        assertEquals(2, (error.details?.get("fields") as List<*>).size)
        service.createPersonalVm(user, request.copy(name = "가".repeat(40), purpose = "나".repeat(100)))
    }

    @Test
    fun `목록에 없는 운영체제는 400이다`() {
        val error = assertThrows<BusinessException> { service.createPersonalVm(user, request.copy(image = "windows")) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        verify(exactly = 0) { vmRepository.save(any()) }
    }

    @Test
    fun `운영체제 최소 사양보다 작으면 최소값을 담아 422로 거절한다`() {
        val error = assertThrows<BusinessException> { service.createPersonalVm(user, request.copy(ssdGb = 3)) }

        assertEquals(ErrorCode.BELOW_MIN_SPEC, error.errorCode)
        assertEquals("ubuntu-24.04", error.details?.get("image"))
        assertEquals(mapOf("vcpu" to 1, "ram_gb" to 1, "ssd_gb" to 4), error.details?.get("min"))
        verify(exactly = 0) { createLock.lock("vm:create") }
    }

    @Test
    fun `쓰는 양과 요청 사양의 합이 1인 한도를 넘으면 넘는 자원을 담아 422로 거절한다`() {
        every { vmService.personalUsage(USER_ID) } returns VmUsage(2, 6, 10)

        val error = assertThrows<BusinessException> { service.createPersonalVm(user, request) }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
        assertEquals("personal", error.details?.get("scope"))
        assertEquals(mapOf("vcpu" to 4, "ram_gb" to 8, "ssd_gb" to 30), error.details?.get("limit"))
        assertEquals(mapOf("vcpu" to 2, "ram_gb" to 6, "ssd_gb" to 10), error.details?.get("used"))
        assertEquals(mapOf("vcpu" to 2, "ram_gb" to 4, "ssd_gb" to 20), error.details?.get("requested"))
        assertEquals(listOf("ram_gb"), error.details?.get("exceeded"))
        verify(exactly = 0) { placementService.place(any()) }
        verify(exactly = 0) { vmRepository.save(any()) }
    }

    @Test
    fun `이미 한도를 넘게 쓰고 있으면 OVER_QUOTA_LEGACY가 먼저다`() {
        every { vmService.personalUsage(USER_ID) } returns VmUsage(5, 2, 2)

        val error = assertThrows<BusinessException> { service.createPersonalVm(user, request) }

        assertEquals(ErrorCode.OVER_QUOTA_LEGACY, error.errorCode)
        assertEquals(listOf("vcpu"), error.details?.get("exceeded"))
    }

    @Test
    fun `관리자의 개인 VM은 1인 한도를 보지 않고 31일 뒤 만료된다`() {
        service.createPersonalVm(AuthenticatedUser(USER_ID, Role.ADMIN), request)

        verify(exactly = 0) { vmService.personalUsage(any()) }
        assertEquals(NOW.plus(Duration.ofDays(31)), saved.captured.expiresAt)
    }

    @Test
    fun `팀 VM은 팀 할당량으로 세고 만든 사람은 created_by에만 남는다`() {
        every { vmService.teamUsage(TEAM_ID) } returns VmUsage(6, 12, 40)

        service.createTeamVm(user, Team(TEAM_ID, "팀", TeamStatus.APPROVED), request)

        val vm = saved.captured
        assertEquals(Owner.Team(TEAM_ID), vm.owner)
        assertEquals(USER_ID, vm.createdBy)
        assertEquals(NOW.plus(Duration.ofDays(31)), vm.expiresAt)
        verify(exactly = 0) { vmService.personalUsage(any()) }
    }

    @Test
    fun `관리자가 만들어도 팀 할당량을 넘으면 거절한다`() {
        every { vmService.teamUsage(TEAM_ID) } returns VmUsage(7, 12, 40)

        val error =
            assertThrows<BusinessException> {
                service.createTeamVm(AuthenticatedUser(USER_ID, Role.ADMIN), Team(TEAM_ID, "팀", TeamStatus.APPROVED), request)
            }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
        assertEquals("team", error.details?.get("scope"))
    }

    @Test
    fun `노드 자리나 Infra 오류는 그대로 올려 트랜잭션을 되돌린다`() {
        every { placementService.place(any()) } throws BusinessException(ErrorCode.NO_NODE_CAPACITY)
        assertEquals(ErrorCode.NO_NODE_CAPACITY, assertThrows<BusinessException> { service.createPersonalVm(user, request) }.errorCode)
        verify(exactly = 0) { vmRepository.save(any()) }

        every { placementService.place(any()) } returns VmPlacement("node-a", 101, "192.0.2.23")
        every { infraClient.createVm(any(), any()) } throws BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        assertEquals(
            ErrorCode.UPSTREAM_UNAVAILABLE,
            assertThrows<BusinessException> { service.createPersonalVm(user, request) }.errorCode,
        )
        verify(exactly = 0) { operationService.attachJob(any(), any()) }
    }

    @Test
    fun `응답과 Infra 요청 문자열에 초기 비밀번호 평문이 나오지 않는다`() {
        val response = service.createPersonalVm(user, request)

        val plain = cipher.decrypt(saved.captured.initialPasswordEncrypted)
        assertTrue(plain.length >= 16)
        assertFalse(plain in response.toString())
        assertFalse(plain in saved.captured.initialPasswordEncrypted)
        assertFalse(plain in infraRequest.captured.toString())
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        val NOW: Instant = Instant.parse("2026-11-30T00:00:00Z")
    }
}
