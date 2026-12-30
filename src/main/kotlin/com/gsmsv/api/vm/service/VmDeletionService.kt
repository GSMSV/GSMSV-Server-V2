package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.dto.CreatedVmResource
import com.gsmsv.api.vm.repository.VmRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val log = KotlinLogging.logger {}

/**
 * VM 삭제 (4.13). `deleting`으로 바꾸고 operation을 등록한 뒤 아래 순서로 진행한다.
 *
 * 1. 포트포워딩 규칙을 빈 집합으로 맞춰(13.6) 모두 회수하고, HTTPS 라우트를 이 VM을 뺀 목록으로 다시 보낸다(13.7)
 * 2. Infra에 VM 지우기를 맡긴다(13.2). Infra가 켜진 VM을 강제로 끄고 VM과 초기 설정 파일을 지운다
 * 3. 작업이 끝나면 [VmDeleteCompletionHandler]가 `deleted`로 남긴다. 행은 지우지 않는다
 *
 * 1·2가 실패하면 operation을 실패로 끝내고 VM은 `deleting`에 남는다. 회수하지 못한 규칙을 남긴 채 성공으로 끝내지 않는다
 * (v1의 유령 DNAT 룰 사고). `DELETE`를 다시 보내면 처음부터 다시 한다. 둘 다 선언형·멱등이라 다시 보내도 된다.
 *
 * 단, 같은 `Idempotency-Key`로 다시 보내면 처음 접수 응답(실패한 operation)이 24시간 동안 그대로 돌아오고 다시 하지 않는다.
 * 접수 응답은 2xx라 보관되기 때문이다 (Contracts-V2 `rules/api-rules.md` 5장). 다시 지우려면 새 키로 보낸다.
 */
@Service
class VmDeletionService(
    private val vmRepository: VmRepository,
    private val operationGuard: VmOperationGuard,
    private val operationService: OperationService,
    private val networkInfraClient: NetworkInfraClient,
    private val domainService: DomainService,
    private val vmInfraClient: VmInfraClient,
    private val auditRecorder: AuditRecorder,
) {
    /**
     * 확인 헤더는 로더를 통과한 뒤에 본다. 볼 수 없는 VM의 이름을 맞혀 볼 수 없게 하려는 것이다.
     *
     * @param vm `Action.DELETE`로 로더를 통과한 VM
     * @param confirmName `X-Confirm-Name` 헤더 값 그대로 (퍼센트 인코딩)
     * @throws BusinessException 확인 헤더가 없으면 400 `VALIDATION_FAILED`, 다르면 400 `CONFIRMATION_MISMATCH`,
     *   만드는 중이면 409 `VM_NOT_READY`, 끝나지 않은 작업이 있으면 409 `OPERATION_IN_PROGRESS`
     */
    @Transactional
    fun beginDeletion(
        actor: RequestActor,
        vm: Vm,
        confirmName: String?,
    ): OperationAcceptedResponse<CreatedVmResource> {
        ConfirmationHeaders.requireName(confirmName, vm.name)
        return begin(actor, vm, actor.userId)
    }

    /**
     * 만료 유예가 끝난 VM을 지운다 (Contracts-V2 기능별 정책 8번). 사용자 삭제와 같은 작업이고 확인 헤더만 보지 않는다.
     *
     * @param vm `SYSTEM`이 `Action.EXPIRE_DELETE`로 로더를 통과한 VM
     */
    @Transactional
    fun beginExpiryDeletion(vm: Vm) {
        begin(SystemActor, vm, SYSTEM_OPERATION_CREATOR)
    }

    private fun begin(
        actor: Actor,
        vm: Vm,
        createdBy: String,
    ): OperationAcceptedResponse<CreatedVmResource> {
        if (vm.status == VmStatus.CREATING) throw BusinessException(ErrorCode.VM_NOT_READY)
        operationGuard.lock(vm)
        if (operationService.hasUnfinished(vm, VmRules.EXCLUSIVE_OPERATIONS)) throw BusinessException(ErrorCode.OPERATION_IN_PROGRESS)

        vm.startDeleting()
        vmRepository.saveAndFlush(vm)
        val operation = operationService.register(OperationType.VM_DELETE, vm, createdBy)
        val grn = GrnParser.format(vm.owner.id, vm.id)
        auditRecorder.record(actor, AuditEventType.VM_DELETE, grn, mapOf("operation_id" to operation.id))
        // 완료 처리가 같은 트랜잭션에서 `deleted`로 바꿀 수 있어 응답 상태는 미리 잡아 둔다 (계약: 항상 `deleting`)
        val resource = CreatedVmResource(grn, VmStatus.DELETING.name.lowercase())

        try {
            reclaimNetwork(vm)
            val accepted = vmInfraClient.deleteVm(vm.id, idempotencyKey = operation.id)
            if (accepted == null) {
                // Infra에 VM이 이미 없다. 지울 것이 없으므로 바로 끝낸다
                operationService.finishWithoutJob(operation.id, error = null)
            } else {
                operationService.attachJob(operation.id, accepted.jobId)
            }
        } catch (e: BusinessException) {
            log.warn { "VM 삭제를 맡기지 못해 작업을 실패로 남긴다: vmId=${vm.id}, operationId=${operation.id}, code=${e.errorCode}" }
            operationService.finishWithoutJob(operation.id, DELETE_FAILED)
        }
        return OperationAcceptedResponse.of(operation, resource)
    }

    /** 포트 규칙은 빈 집합을 보내 모두 회수하고, HTTPS 라우트는 삭제 중인 VM이 빠진 목록으로 다시 보낸다. 차이 계산은 Go가 한다 */
    private fun reclaimNetwork(vm: Vm) {
        // 내부 IP가 없는 VM(만들기 실패 등)은 포트 규칙을 받은 적이 없다
        vm.internalIp?.let { networkInfraClient.syncVmPorts(vm.id, it, emptyList()) }
        domainService.resyncRoutes()
    }

    private companion object {
        val DELETE_FAILED = OperationError("OPERATION_FAILED", "VM을 지우지 못했습니다. 잠시 뒤 다시 삭제해 주세요.", retryable = true)
    }
}
