package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * VM 삭제의 시작. VM을 `deleting`으로 바꾸는 것과 operation 등록을 한 트랜잭션으로 커밋한다. Infra는 부르지 않는다.
 *
 * 둘이 함께 커밋되므로, 그 뒤 서버가 죽어도 `deleting`인 VM에는 끝나지 않은 operation이 남고 [VmDeletionPoller]가 이어서 한다
 */
@Service
class VmDeletionStarter(
    private val vmRepository: VmRepository,
    private val operationGuard: VmOperationGuard,
    private val operationService: OperationService,
    private val auditRecorder: AuditRecorder,
) {
    /**
     * 바깥에 트랜잭션이 있으면(만료 처리·팀 해체) 거기에 참여한다.
     *
     * @throws BusinessException 만드는 중이면 409 `VM_NOT_READY`, 끝나지 않은 작업이 있으면 409 `OPERATION_IN_PROGRESS`
     */
    @Transactional
    fun start(
        actor: Actor,
        vm: Vm,
        createdBy: String,
    ): Operation {
        if (vm.status == VmStatus.CREATING) throw BusinessException(ErrorCode.VM_NOT_READY)
        operationGuard.lock(vm)
        if (operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)) throw BusinessException(ErrorCode.OPERATION_IN_PROGRESS)

        vm.startDeleting()
        vmRepository.saveAndFlush(vm)
        val operation = operationService.register(OperationType.VM_DELETE, vm, createdBy)
        auditRecorder.record(
            actor,
            AuditEventType.VM_DELETE,
            GrnParser.format(vm.owner.id, vm.id),
            mapOf("operation_id" to operation.id),
        )
        return operation
    }
}
