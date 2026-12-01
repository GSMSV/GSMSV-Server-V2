package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.infra.vm.InfraVmResizeRequest
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.dto.CreatedVmResource
import com.gsmsv.api.vm.dto.ResizeVmRequest
import com.gsmsv.api.vm.repository.VmCreateLock
import com.gsmsv.api.vm.repository.VmRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * VM 사양 변경 (4.12). 검사를 통과하면 목표 사양을 접수해 두고([Vm.requestResize]) Infra에 작업(13.4)을 맡긴 뒤 `202`로 답한다.
 *
 * 실제 사양은 작업이 끝난 뒤 [VmResizeCompletionHandler]가 가상화 서버의 값으로 맞춘다. 접수한 목표 값은 그동안 한도에 센다.
 * 켜진 VM의 vCPU·RAM은 다시 켤 때 적용된다 (Internal 13.4). 그 사이 상세의 `restart_required`가 `true`다.
 */
@Service
class VmResizeService(
    private val vmRepository: VmRepository,
    private val createLock: VmCreateLock,
    private val imageService: VmImageService,
    private val quotaGuard: VmQuotaGuard,
    private val placementService: VmPlacementService,
    private val operationService: OperationService,
    private val vmInfraClient: VmInfraClient,
    private val auditRecorder: AuditRecorder,
) {
    /**
     * 검사 순서: 본문 → 상태 → 끝나지 않은 작업 → SSD 줄이기 → 최소 사양 → 한도 → 노드 자리 (Contracts-V2 `openapi/vm.yaml` 4.12).
     * 한도는 늘어나는 양만 센다. 어느 단계에서 실패해도 트랜잭션이 되돌아가 목표 값과 operation이 남지 않는다.
     *
     * @param vm `Action.RESIZE`로 로더를 통과한 VM
     */
    @Transactional
    fun resize(
        actor: RequestActor,
        vm: Vm,
        request: ResizeVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> {
        if (request.vcpu == null && request.ramGb == null && request.ssdGb == null) {
            throw VmRules.fieldError("vcpu", "vcpu, ram_gb, ssd_gb 중 하나는 보내야 합니다.")
        }
        val current = VmSpecRequest(vm.vcpu, vm.ramGb, vm.ssdGb)
        val target = VmSpecRequest(request.vcpu ?: vm.vcpu, request.ramGb ?: vm.ramGb, request.ssdGb ?: vm.ssdGb)
        if (target == current) throw VmRules.fieldError("vcpu", "지금 사양과 같습니다.")

        vm.resizeBlock()?.let { throw VmRules.blocked(it) }
        if (operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)) throw BusinessException(ErrorCode.OPERATION_IN_PROGRESS)
        if (target.ssdGib < current.ssdGib) {
            throw BusinessException(
                ErrorCode.DISK_SHRINK_NOT_ALLOWED,
                details = mapOf("current_ssd_gb" to current.ssdGib, "requested_ssd_gb" to target.ssdGib),
            )
        }
        // 목록에서 빠진 운영체제(v1에서 옮겨 온 VM 등)는 최소 사양을 알 수 없어 검사하지 않는다
        imageService.find(vm.image)?.let { VmRules.requireMinSpec(it, target) }

        // 생성과 같은 잠금으로 한도·노드 자리 검사를 한 줄로 세운다
        createLock.lock()
        val increase =
            VmSpecRequest(
                vcpu = (target.vcpu - current.vcpu).coerceAtLeast(0),
                ramGib = (target.ramGib - current.ramGib).coerceAtLeast(0),
                ssdGib = (target.ssdGib - current.ssdGib).coerceAtLeast(0),
            )
        if (!isAdminOwnVm(actor, vm)) quotaGuard.check(vm.owner, increase)
        // v1에서 옮겨 온 VM은 노드를 모를 수 있다. 그때는 Proxmox가 자리를 판단한다
        vm.node?.let { placementService.requireCapacity(it, increase) }

        vm.requestResize(target.vcpu, target.ramGib, target.ssdGib)
        vmRepository.saveAndFlush(vm)
        val operation = operationService.register(OperationType.VM_RESIZE, vm, actor.userId)
        val grn = GrnParser.format(vm.owner.id, vm.id)
        auditRecorder.record(actor, AuditEventType.VM_RESIZE, grn, mapOf("operation_id" to operation.id))
        val accepted =
            vmInfraClient.resizeVm(
                vm.id,
                // 바뀌는 칸만 보낸다
                InfraVmResizeRequest(
                    vcpu = target.vcpu.takeIf { it != current.vcpu },
                    memoryMb = target.ramGib.takeIf { it != current.ramGib }?.let { it * MIB_PER_GIB },
                    ssdGb = target.ssdGib.takeIf { it != current.ssdGib },
                ),
                idempotencyKey = operation.id,
            )
        operationService.attachJob(operation.id, accepted.jobId)
        return OperationAcceptedResponse.of(operation, CreatedVmResource(grn, vm.status.name.lowercase()))
    }

    /**
     * 관리자의 개인 VM에는 1인 한도를 적용하지 않는다 (27번 3장). 소유자의 역할은 이 자원에 없으므로
     * 관리자가 자기 개인 VM을 바꿀 때만 면제한다. 팀 VM은 관리자가 바꿔도 팀 할당량을 적용한다.
     */
    private fun isAdminOwnVm(
        actor: RequestActor,
        vm: Vm,
    ): Boolean = actor is AdminActor && vm.owner == Owner.User(actor.userId)

    private companion object {
        const val MIB_PER_GIB = 1024
    }
}
