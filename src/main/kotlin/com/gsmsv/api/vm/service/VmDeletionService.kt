package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.PortForwardService
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.dto.CreatedVmResource
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service

private val log = KotlinLogging.logger {}

/**
 * VM 삭제 (4.13). `deleting`으로 바꾸고 operation을 등록해 커밋한 뒤([VmDeletionStarter]) 트랜잭션 밖에서 아래 순서로 진행한다
 * (내부 API 공통 규약 7장·11장: DB 트랜잭션 안에서 Infra를 부르지 않는다).
 *
 * 1. 포트포워딩 규칙을 빈 집합으로 맞춰(13.6) 모두 회수하고, HTTPS 라우트를 이 VM을 뺀 목록으로 다시 보낸다(13.7)
 * 2. Infra에 VM 지우기를 맡긴다(13.2). Infra가 켜진 VM을 강제로 끄고 VM과 초기 설정 파일을 지운다
 * 3. 작업이 끝나면 [VmDeleteCompletionHandler]가 `deleted`로 남긴다. 행은 지우지 않는다
 *
 * 1·2가 실패하면 operation을 실패로 끝내고 VM은 `deleting`에 남는다. 회수하지 못한 규칙을 남긴 채 성공으로 끝내지 않는다
 * (v1의 유령 DNAT 룰 사고). `DELETE`를 다시 보내면 처음부터 다시 한다. 둘 다 선언형·멱등이라 다시 보내도 된다.
 *
 * 커밋한 뒤 서버가 죽거나 결과를 DB에 적지 못하면 operation이 끝나지 않은 채 남는다. [VmDeletionPoller]가 1부터 이어서 한다.
 *
 * 단, 같은 `Idempotency-Key`로 다시 보내면 처음 접수 응답(실패한 operation)이 24시간 동안 그대로 돌아오고 다시 하지 않는다.
 * 접수 응답은 2xx라 보관되기 때문이다 (Contracts-V2 `rules/api-rules.md` 5장). 다시 지우려면 새 키로 보낸다.
 */
@Service
class VmDeletionService(
    private val starter: VmDeletionStarter,
    private val operationService: OperationService,
    private val portForwardService: PortForwardService,
    private val domainService: DomainService,
    private val vmInfraClient: VmInfraClient,
) {
    /**
     * 확인 헤더는 로더를 통과한 뒤에 본다. 볼 수 없는 VM의 이름을 맞혀 볼 수 없게 하려는 것이다. 트랜잭션 안에서 부르지 않는다.
     *
     * @param vm `Action.DELETE`로 로더를 통과한 VM
     * @param confirmName `X-Confirm-Name` 헤더 값 그대로 (퍼센트 인코딩)
     * @throws BusinessException 확인 헤더가 없으면 400 `VALIDATION_FAILED`, 다르면 400 `CONFIRMATION_MISMATCH`,
     *   만드는 중이면 409 `VM_NOT_READY`, 끝나지 않은 작업이 있으면 409 `OPERATION_IN_PROGRESS`
     */
    fun beginDeletion(
        actor: RequestActor,
        vm: Vm,
        confirmName: String?,
    ): OperationAcceptedResponse<CreatedVmResource> {
        ConfirmationHeaders.requireName(confirmName, vm.name)
        val operation = starter.start(actor, vm, actor.userId)
        val result = handOver(operation, vm)
        // 완료 처리가 이미 `deleted`로 바꿨을 수 있지만 응답 상태는 계약대로 항상 `deleting`이다
        val resource = CreatedVmResource(GrnParser.format(vm.owner.id, vm.id), VmStatus.DELETING.name.lowercase())
        return OperationAcceptedResponse.of(result, resource)
    }

    /**
     * 삭제를 시작만 하고 Infra에 맡기는 일은 [VmDeletionPoller]에 넘긴다. 부르는 쪽이 이미 트랜잭션 안이라
     * 여기서 Infra를 부르면 응답을 기다리는 동안 그 트랜잭션이 열려 있게 되는 경우(팀 해체)에 쓴다.
     *
     * @param vm `Action.DELETE`로 로더를 통과한 VM
     */
    fun scheduleDeletion(
        actor: RequestActor,
        vm: Vm,
    ): Operation = starter.start(actor, vm, actor.userId)

    /**
     * 만료 유예가 끝난 VM을 지운다 (Contracts-V2 기능별 정책 8번). 사용자 삭제와 같은 작업이고 확인 헤더만 보지 않는다.
     * 만료 스케줄러의 트랜잭션 안에서 불리므로 [scheduleDeletion]처럼 시작만 한다.
     *
     * @param vm `SYSTEM`이 `Action.EXPIRE_DELETE`로 로더를 통과한 VM
     */
    fun beginExpiryDeletion(vm: Vm) {
        starter.start(SystemActor, vm, SYSTEM_OPERATION_CREATOR)
    }

    /**
     * 삭제를 시작한 VM을 회수하고 Infra에 맡긴다. 트랜잭션 밖에서 부른다.
     *
     * 같은 [operation]으로 두 번 불러도 된다. 회수는 선언형이고, 지우기는 operation id가 멱등 키라 Infra가 처음 작업을 다시 준다.
     *
     * @return 맡긴 뒤의 operation. 결과를 DB에 적지 못했으면 넘겨받은 [operation] 그대로다
     */
    fun handOver(
        operation: Operation,
        vm: Vm,
    ): Operation {
        check(vm.status == VmStatus.DELETING) { "삭제를 시작한 VM만 Infra에 맡길 수 있습니다: ${vm.id}" }
        val outcome =
            try {
                portForwardService.reclaimAllOf(vm)
                domainService.resyncRoutes()
                Result.success(vmInfraClient.deleteVm(vm.id, idempotencyKey = operation.id))
            } catch (e: BusinessException) {
                log.warn { "VM 삭제를 맡기지 못해 작업을 실패로 남긴다: vmId=${vm.id}, operationId=${operation.id}, code=${e.errorCode}" }
                Result.failure(e)
            } catch (e: Exception) {
                log.error(e) { "VM 삭제를 맡기지 못해 작업을 실패로 남긴다: vmId=${vm.id}, operationId=${operation.id}" }
                Result.failure(e)
            }
        return try {
            outcome.fold(
                onSuccess = { accepted ->
                    if (accepted == null) {
                        // Infra에 VM이 이미 없다. 지울 것이 없으므로 바로 끝낸다
                        operationService.finishWithoutJob(operation.id, error = null)
                    } else {
                        operationService.attachJob(operation.id, accepted.jobId)
                    }
                },
                onFailure = { operationService.finishWithoutJob(operation.id, DELETE_FAILED) },
            )
            operationService.current(operation.id)
        } catch (e: Exception) {
            // 삭제 시작은 이미 커밋했다. 오류로 답하면 사용자는 접수되지 않은 줄 안다. 끝나지 않은 operation은 폴러가 이어서 한다
            log.error(e) { "VM 삭제를 맡긴 결과를 적지 못했다: vmId=${vm.id}, operationId=${operation.id}" }
            operation
        }
    }

    private companion object {
        val DELETE_FAILED = OperationError("OPERATION_FAILED", "VM을 지우지 못했습니다. 잠시 뒤 다시 삭제해 주세요.", retryable = true)
    }
}
