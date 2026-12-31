package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.response.CreatedByResponse
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.response.OwnerResponse
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.dto.PortForwardListResponse
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.FirewallRuleService
import com.gsmsv.api.network.service.PortForwardService
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.service.UserService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.dto.VmDetailResponse
import com.gsmsv.api.vm.dto.VmSpecResponse
import com.gsmsv.api.vm.dto.VmSshResponse
import com.gsmsv.api.vm.dto.VmSummaryResponse
import com.gsmsv.api.vm.dto.VmUsageResponse
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val log = KotlinLogging.logger {}

/**
 * VM 목록·상세 (Instance 4.5·4.6). 상세는 로더가 돌려준 [Vm]을 받고, 목록은 `listVisible`로만 꺼낸다.
 *
 * 전원·사용률은 [VmLiveStatusReader]로 덧붙인다. 상세의 `restart_required`는 Infra VM 상태(13.1)에서 읽는다.
 * 두 값을 못 받아도 응답은 실패하지 않는다.
 */
@Service
class VmQueryService(
    private val loader: ServiceResourceLoader,
    private val reader: VmResourceReader,
    private val permissionsResolver: PermissionsResolver,
    private val liveStatusReader: VmLiveStatusReader,
    private val userService: UserService,
    private val teamService: TeamService,
    private val domainService: DomainService,
    private val portForwardService: PortForwardService,
    private val firewallRuleService: FirewallRuleService,
    private val vmInfraClient: VmInfraClient,
) {
    /** [owner]가 null이면 볼 수 있는 VM 전부, 볼 수 없는 소유자면 404다 */
    @Transactional(readOnly = true)
    fun list(
        actor: Actor,
        owner: Owner?,
        page: CursorPageRequest,
    ): CursorPage<VmSummaryResponse> {
        val cursor = page.decodedCursor()
        val rows =
            loader
                .listVisible(actor, reader, owner)
                .sortedWith(compareByDescending<Vm> { it.createdAt }.thenByDescending { it.id })
                .filter { cursor == null || it.createdAt < cursor.createdAt || (it.createdAt == cursor.createdAt && it.id < cursor.id) }
                .take(page.limit + 1)
        val ownerNames = ownerNamesOf(rows.take(page.limit).map { it.owner })
        return CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }) {
            toSummary(actor, it, ownerNames[it.owner].orEmpty())
        }
    }

    @Transactional(readOnly = true)
    fun get(
        actor: Actor,
        vm: Vm,
    ): VmDetailResponse {
        val owner = vm.owner
        val users = userService.findSummariesByIds(listOfNotNull(owner.id.takeIf { owner is Owner.User }))
        val creatorName = userService.findActiveNamesByIds(listOf(vm.createdBy))[vm.createdBy]
        val ownerName =
            when (owner) {
                is Owner.User -> users[owner.id]?.name.orEmpty()
                is Owner.Team -> teamService.findById(owner.id)?.name.orEmpty()
            }
        val live = liveStatusReader.read(vm)
        val portForwards = portForwardService.list(vm)
        return VmDetailResponse(
            grn = GrnParser.format(owner.id, vm.id),
            id = vm.id,
            name = vm.name,
            owner = OwnerResponse.of(owner, ownerName),
            status = vm.status.name.lowercase(),
            powerState = live.powerState.name.lowercase(),
            image = vm.image,
            spec = specOf(vm),
            usage = usageOf(live),
            internalIp = vm.internalIp,
            purpose = vm.purpose,
            initialized = vm.initialized,
            restartRequired = restartRequiredOf(vm),
            ssh = sshOf(vm, portForwards),
            // 자동 스냅샷 설정은 스냅샷 기능과 함께 저장한다. 그전까지는 꺼진 것으로 본다
            autoSnapshot = false,
            snapshots = emptyList(),
            portForwards = portForwards.items,
            domains = domainService.list(vm).items,
            firewallRules = firewallRuleService.list(vm, ALL_FIREWALL_RULES).items,
            createdBy = CreatedByResponse.of(creatorName),
            createdAt = vm.createdAt,
            updatedAt = vm.updatedAt,
            expiresAt = vm.expiresAt,
            permissions = permissionsResolver.resolve(actor, vm, DETAIL_ACTIONS),
        )
    }

    /** 저장된 SSH 포트포워딩(VM당 하나)의 외부 포트로 만든다. 사용자가 그 규칙을 지웠으면 null이다 */
    private fun sshOf(
        vm: Vm,
        portForwards: PortForwardListResponse,
    ): VmSshResponse? {
        val port = portForwards.items.firstOrNull { it.kind == PortForwardKind.SSH.wire }?.externalPort ?: return null
        val user = vm.initialUsername
        val host = portForwards.publicHost
        return VmSshResponse(user = user, host = host, port = port, command = "ssh $user@$host -p $port")
    }

    /** 가상화 서버에 VM이 있는 상태에서만 묻는다. 못 받으면 false로 둔다 */
    private fun restartRequiredOf(vm: Vm): Boolean {
        if (vm.status != VmStatus.ACTIVE && vm.status != VmStatus.SUSPENDED) return false
        return try {
            vmInfraClient.getVm(vm.id)?.restartRequired ?: false
        } catch (e: Exception) {
            log.warn { "VM 재시작 필요 여부를 받지 못했습니다: vmId=${vm.id}, error=${e.javaClass.simpleName}" }
            false
        }
    }

    private fun toSummary(
        actor: Actor,
        vm: Vm,
        ownerName: String,
    ): VmSummaryResponse {
        val live = liveStatusReader.read(vm)
        return VmSummaryResponse(
            grn = GrnParser.format(vm.owner.id, vm.id),
            id = vm.id,
            name = vm.name,
            owner = OwnerResponse.of(vm.owner, ownerName),
            status = vm.status.name.lowercase(),
            powerState = live.powerState.name.lowercase(),
            image = vm.image,
            spec = specOf(vm),
            usage = usageOf(live),
            internalIp = vm.internalIp,
            purpose = vm.purpose,
            createdAt = vm.createdAt,
            expiresAt = vm.expiresAt,
            permissions = permissionsResolver.resolve(actor, vm, LIST_ACTIONS),
        )
    }

    /** 한 페이지의 소유자 이름을 한 번에 읽는다. 사용자는 한 번에, 팀은 서로 다른 팀마다 한 번 읽는다 */
    private fun ownerNamesOf(owners: List<Owner>): Map<Owner, String> {
        val distinct = owners.toSet()
        val users = userService.findSummariesByIds(distinct.filterIsInstance<Owner.User>().map { it.id })
        return distinct.associateWith { owner ->
            when (owner) {
                is Owner.User -> users[owner.id]?.name.orEmpty()
                is Owner.Team -> teamService.findById(owner.id)?.name.orEmpty()
            }
        }
    }

    private fun specOf(vm: Vm) = VmSpecResponse(vcpu = vm.vcpu, ramGb = vm.ramGb, ssdGb = vm.ssdGb)

    private fun usageOf(live: VmLiveStatus) =
        live.usage?.let {
            VmUsageResponse(cpuPercent = it.cpuPercent, memoryPercent = it.memoryPercent, uptimeSec = it.uptimeSec)
        }

    private companion object {
        /** 상세는 규칙을 나누지 않고 전부 준다. VM당 한도(20개)보다 큰 최대 페이지로 한 번에 읽는다 */
        val ALL_FIREWALL_RULES = CursorPageRequest(limit = CursorPageRequest.MAX_LIMIT)

        /** 목록 화면 버튼에 필요한 동작만 (Contracts-V2 `VmListPermissions`) */
        val LIST_ACTIONS = listOf(Action.DELETE, Action.POWER, Action.EXTEND)

        /** Contracts-V2 `VmPermissions` 순서 */
        val DETAIL_ACTIONS =
            listOf(
                Action.VIEW,
                Action.VIEW_ACCESS_INFO,
                Action.UPDATE,
                Action.DELETE,
                Action.POWER,
                Action.RESIZE,
                Action.SNAPSHOT,
                Action.PORT_FORWARD,
                Action.FIREWALL,
                Action.DOMAIN,
                Action.EXTEND,
            )
    }
}
