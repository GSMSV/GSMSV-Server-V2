package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.infra.vm.InfraVmPowerAction
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmBlock
import com.gsmsv.api.vm.domain.VmPowerAction
import com.gsmsv.api.vm.dto.CreatedVmResource
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * VM 전원 제어 (4.10). 사용 규칙을 판단하고 Infra에 작업(13.3)을 맡긴 뒤 `202`로 답한다.
 * 전원 상태는 저장하지 않으므로 작업이 끝난 뒤 맞출 DB 값이 없다.
 *
 * Server는 지금 전원 상태를 묻지 않는다. 이미 그 상태면 Infra가 바로 성공으로 끝낸다.
 * 관리자의 개인 VM도 만료 차단을 면제하지 않는다 (v1은 면제했다, Contracts-V2 `openapi/vm.yaml` 4.10).
 */
@Service
class VmPowerService(
    private val operationGuard: VmOperationGuard,
    private val operationService: OperationService,
    private val vmInfraClient: VmInfraClient,
    private val auditRecorder: AuditRecorder,
) {
    /**
     * 검사 순서: 상태 → 끝나지 않은 작업 → 만료 → 초기 설정 (Contracts-V2 `openapi/vm.yaml` 4.10).
     * Infra 호출이 실패하면 트랜잭션이 되돌아가 operation이 남지 않는다.
     *
     * @param vm `Action.POWER`로 로더를 통과한 VM
     * @throws BusinessException 409 `VM_NOT_READY`·`CONFLICT`·`OPERATION_IN_PROGRESS`·`VM_EXPIRED`·`VM_INITIALIZING`
     */
    @Transactional
    fun power(
        actor: RequestActor,
        vm: Vm,
        action: VmPowerAction,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val block = vm.powerBlock(action)
        if (block == VmBlock.NOT_READY || block == VmBlock.WRONG_STATE) throw VmRules.blocked(block)
        operationGuard.lock(vm)
        if (operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)) throw BusinessException(ErrorCode.OPERATION_IN_PROGRESS)
        block?.let { throw VmRules.blocked(it) }

        val operation = operationService.register(OperationType.VM_POWER, vm, actor.userId)
        val grn = GrnParser.format(vm.owner.id, vm.id)
        auditRecorder.record(actor, AuditEventType.VM_POWER, grn, mapOf("operation_id" to operation.id, "action" to action.value))
        val accepted = vmInfraClient.powerVm(vm.id, action.toInfra(), idempotencyKey = operation.id)
        operationService.attachJob(operation.id, accepted.jobId)
        return OperationAcceptedResponse.of(operation, CreatedVmResource(grn, vm.status.name.lowercase()))
    }

    private fun VmPowerAction.toInfra() =
        when (this) {
            VmPowerAction.START -> InfraVmPowerAction.START
            VmPowerAction.STOP -> InfraVmPowerAction.STOP
            VmPowerAction.SHUTDOWN -> InfraVmPowerAction.SHUTDOWN
            VmPowerAction.REBOOT -> InfraVmPowerAction.REBOOT
        }
}
