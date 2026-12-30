package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.infra.vm.InfraVmState
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.infra.vm.VmLiveState
import com.gsmsv.api.infra.vm.VmPower
import com.gsmsv.api.network.dto.DomainLimits
import com.gsmsv.api.network.dto.DomainListResponse
import com.gsmsv.api.network.dto.DomainResponse
import com.gsmsv.api.network.dto.FirewallRuleLimits
import com.gsmsv.api.network.dto.FirewallRulePageResponse
import com.gsmsv.api.network.dto.FirewallRuleResponse
import com.gsmsv.api.network.dto.PortForwardLimits
import com.gsmsv.api.network.dto.PortForwardListResponse
import com.gsmsv.api.network.dto.PortForwardResponse
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.FirewallRuleService
import com.gsmsv.api.network.service.PortForwardService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.dto.UserSummary
import com.gsmsv.api.user.service.UserService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.dto.VmSshResponse
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VmQueryServiceTest {
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<VmResourceReader>()
    private val permissions = mockk<PermissionsResolver>()
    private val liveStatus = mockk<VmLiveStatusReader>()
    private val users = mockk<UserService>()
    private val teams = mockk<TeamService>()
    private val domains = mockk<DomainService>()
    private val portForwards = mockk<PortForwardService>()
    private val firewallRules = mockk<FirewallRuleService>()
    private val vmInfraClient = mockk<VmInfraClient>()
    private val service =
        VmQueryService(
            loader,
            reader,
            permissions,
            liveStatus,
            users,
            teams,
            domains,
            portForwards,
            firewallRules,
            vmInfraClient,
        )
    private val actor = UserActor(USER_ID)

    @Test
    fun `목록은 생성 최신 순으로 커서 페이지를 나눈다`() {
        val old = vm("vm-aaaaaaaaaaaa", 1)
        val middle = vm("vm-bbbbbbbbbbbb", 2)
        val newest = vm("vm-cccccccccccc", 3)
        every { loader.listVisible(actor, reader, null) } returns listOf(old, newest, middle)
        stubNamesAndPermissions()
        every { liveStatus.read(any()) } returns RUNNING

        val first = service.list(actor, null, CursorPageRequest(limit = 2))
        assertEquals(listOf(newest.id, middle.id), first.items.map { it.id })
        assertNotNull(first.nextCursor)

        val second = service.list(actor, null, CursorPageRequest(cursor = first.nextCursor, limit = 2))
        assertEquals(listOf(old.id), second.items.map { it.id })
        assertNull(second.nextCursor)
    }

    @Test
    fun `목록 항목은 명세 칸을 채우고 목록 버튼 동작만 판단한다`() {
        val vm = vm("vm-k3m9x2p7q4ta", 1, Owner.Team(TEAM_ID), purpose = "주문 API").also { it.markActive("192.0.2.10") }
        every { loader.listVisible(actor, reader, Owner.Team(TEAM_ID)) } returns listOf(vm)
        every { users.findSummariesByIds(any()) } returns emptyMap()
        every { teams.findById(TEAM_ID) } returns Team(TEAM_ID, "주문팀")
        val actions = slot<Collection<Action>>()
        every { permissions.resolve(actor, vm, capture(actions)) } returns mapOf("delete" to false)
        every { liveStatus.read(vm) } returns RUNNING

        val item = service.list(actor, Owner.Team(TEAM_ID), CursorPageRequest()).items.single()

        assertEquals("grn:$TEAM_ID:vm-k3m9x2p7q4ta", item.grn)
        assertEquals("주문팀", item.owner.name)
        assertEquals("active", item.status)
        assertEquals("running", item.powerState)
        assertEquals(12.5, item.usage?.cpuPercent)
        assertEquals("192.0.2.10", item.internalIp)
        assertEquals("주문 API", item.purpose)
        assertEquals(2, item.spec.vcpu)
        assertEquals(listOf(Action.DELETE, Action.POWER, Action.EXTEND), actions.captured.toList())
    }

    @Test
    fun `실시간 값을 못 받은 VM만 unknown이다`() {
        val ok = vm("vm-aaaaaaaaaaaa", 1)
        val broken = vm("vm-bbbbbbbbbbbb", 2)
        every { loader.listVisible(actor, reader, null) } returns listOf(ok, broken)
        stubNamesAndPermissions()
        every { liveStatus.read(ok) } returns RUNNING
        every { liveStatus.read(broken) } returns VmLiveStatus.UNKNOWN

        val items = service.list(actor, null, CursorPageRequest()).items.associateBy { it.id }

        assertEquals("running", items.getValue(ok.id).powerState)
        assertEquals("unknown", items.getValue(broken.id).powerState)
        assertNull(items.getValue(broken.id).usage)
    }

    @Test
    fun `상세는 하위 자원과 전체 permissions를 한 응답에 담는다`() {
        val vm = vm("vm-k3m9x2p7q4ta", 1).also { it.markActive("192.0.2.10") }
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to UserSummary(USER_ID, "홍길동", "a@example.com"))
        every { users.findActiveNamesByIds(any()) } returns mapOf(USER_ID to "홍길동")
        val actions = slot<Collection<Action>>()
        every { permissions.resolve(actor, vm, capture(actions)) } returns mapOf("view" to true)
        every { liveStatus.read(vm) } returns VmLiveStatus.UNKNOWN
        val domain = DomainResponse("domain-4k8m2q9t", "order-api", "https://order-api.example.com", 8080, "synced")
        every { domains.list(vm) } returns DomainListResponse(listOf(domain), DomainLimits(perVm = 2))
        stubNetwork(vm, listOf(SSH_PORT, CUSTOM_PORT), listOf(FIREWALL_RULE))
        every { vmInfraClient.getVm(vm.id) } returns null

        val detail = service.get(actor, vm)

        assertEquals("grn:$USER_ID:vm-k3m9x2p7q4ta", detail.grn)
        assertEquals("홍길동", detail.owner.name)
        assertEquals("홍길동", detail.createdBy?.name)
        assertEquals("unknown", detail.powerState)
        assertNull(detail.usage)
        assertEquals(listOf(domain), detail.domains)
        assertEquals(listOf(SSH_PORT, CUSTOM_PORT), detail.portForwards)
        assertEquals(listOf(FIREWALL_RULE), detail.firewallRules)
        assertEquals(VmSshResponse("ubuntu", "vm.example.com", 20022, "ssh ubuntu@vm.example.com -p 20022"), detail.ssh)
        assertTrue(detail.snapshots.isEmpty())
        assertEquals(11, actions.captured.size)
        assertEquals(Action.VIEW, actions.captured.first())
        assertFalse(detail.restartRequired)
    }

    @Test
    fun `SSH 포트포워딩이 없으면 내부 포트 22인 커스텀 포트가 있어도 ssh는 null이다`() {
        val vm = stubDetail()
        val custom = CUSTOM_PORT.copy(internalPort = 22)
        stubNetwork(vm, listOf(custom), emptyList())
        every { vmInfraClient.getVm(vm.id) } returns null

        val detail = service.get(actor, vm)

        assertNull(detail.ssh)
        assertEquals(listOf(custom), detail.portForwards)
    }

    @Test
    fun `상세는 방화벽 규칙을 VM당 한도까지 한 번에 읽는다`() {
        val vm = stubDetail()
        val page = slot<CursorPageRequest>()
        every { firewallRules.list(vm, capture(page)) } returns
            FirewallRulePageResponse(enabled = true, items = emptyList(), limits = FirewallRuleLimits(20), nextCursor = null)
        every { vmInfraClient.getVm(vm.id) } returns null

        service.get(actor, vm)

        assertNull(page.captured.cursor)
        assertTrue(page.captured.limit >= FirewallRuleService.PER_VM_LIMIT)
    }

    @Test
    fun `상세의 restart_required는 Infra VM 상태에서 읽는다`() {
        val vm = stubDetail()
        every { vmInfraClient.getVm(vm.id) } returns infraState(vm.id, restartRequired = true)

        assertTrue(service.get(actor, vm).restartRequired)
    }

    @Test
    fun `Infra VM 상태를 못 받으면 restart_required는 false고 상세는 실패하지 않는다`() {
        val vm = stubDetail()
        every { vmInfraClient.getVm(vm.id) } throws RuntimeException("down")

        assertFalse(service.get(actor, vm).restartRequired)
    }

    private fun stubDetail(): Vm {
        val vm = vm("vm-k3m9x2p7q4ta", 1).also { it.markActive("192.0.2.10") }
        stubNamesAndPermissions()
        every { liveStatus.read(vm) } returns RUNNING
        every { domains.list(vm) } returns DomainListResponse(emptyList(), DomainLimits(perVm = 2))
        stubNetwork(vm, emptyList(), emptyList())
        return vm
    }

    private fun stubNetwork(
        vm: Vm,
        ports: List<PortForwardResponse>,
        rules: List<FirewallRuleResponse>,
    ) {
        every { portForwards.list(vm) } returns PortForwardListResponse(ports, "vm.example.com", PortForwardLimits(custom = 30))
        every { firewallRules.list(vm, any()) } returns
            FirewallRulePageResponse(enabled = true, items = rules, limits = FirewallRuleLimits(20), nextCursor = null)
    }

    private fun infraState(
        vmId: String,
        restartRequired: Boolean,
    ) = InfraVmState(
        id = vmId,
        node = "node-a",
        vmid = 100,
        power = VmPower.RUNNING,
        vcpu = 4,
        memoryMb = 4096,
        ssdGb = 40,
        lock = null,
        provisioned = true,
        observedAt = Instant.parse("2026-11-14T09:00:05Z"),
        restartRequired = restartRequired,
    )

    private fun stubNamesAndPermissions() {
        every { users.findActiveNamesByIds(any()) } returns mapOf(USER_ID to "홍길동")
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to UserSummary(USER_ID, "홍길동", "a@example.com"))
        every { permissions.resolve(actor, any<Vm>(), any()) } returns mapOf("delete" to true)
    }

    private fun vm(
        id: String,
        day: Long,
        owner: Owner = Owner.User(USER_ID),
        purpose: String? = null,
    ) = Vm(
        id = id,
        initialName = "VM $day",
        purpose = purpose,
        ownerType = if (owner is Owner.User) Vm.OwnerType.USER else Vm.OwnerType.TEAM,
        ownerId = owner.id,
        image = "ubuntu-24.04",
        vcpu = 2,
        ramGb = 4,
        ssdGb = 40,
        initialUsername = "ubuntu",
        initialPasswordEncrypted = "encrypted",
        createdBy = USER_ID,
        initialExpiresAt = Instant.parse("2027-01-01T00:00:00Z"),
        initialCreatedAt = Instant.parse("2026-11-01T00:00:00Z").plusSeconds(day * 86_400),
    )

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
        val SSH_PORT = PortForwardResponse("port-5q8w3n7z", "ssh", 20022, 22, "tcp", null, null)
        val CUSTOM_PORT = PortForwardResponse("port-6r9x4p8a", "custom", 30080, 8080, "tcp", "203.0.113.0/24", "개발용")
        val FIREWALL_RULE = FirewallRuleResponse("fwrule-7s2y5q9b", "accept", "in", "tcp", "8080", null)
        val RUNNING =
            VmLiveStatus(VmPowerState.RUNNING, VmLiveState(VmPower.RUNNING, cpuPercent = 12.5, memoryPercent = 40.0, uptimeSec = 60))
    }
}
