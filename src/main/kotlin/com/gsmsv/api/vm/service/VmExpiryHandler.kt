package com.gsmsv.api.vm.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.lifecycle.ExpiringResourceHandler
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.lifecycle.StopResult
import com.gsmsv.api.infra.vm.InfraVmPowerAction
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.infra.vm.VmPower
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * VM 만료 처리 (Contracts-V2 기능별 정책 8번 "정지할 때 하는 일").
 *
 * 정지하면 운영체제에 종료를 요청한다(`shutdown`). Infra는 최대 대기 시간 안에 꺼지지 않으면 작업을 실패로 끝내고
 * 강제로 끄지 않으므로, 다음 회차에도 켜져 있으면 강제로 끈다(`stop`). 꺼졌는지는 매 회차 Infra의 지금 상태로 본다.
 */
@Component
class VmExpiryHandler(
    private val vmRepository: VmRepository,
    private val loader: ServiceResourceLoader,
    private val reader: VmResourceReader,
    private val operationGuard: VmOperationGuard,
    private val operationService: OperationService,
    private val deletionService: VmDeletionService,
    private val vmInfraClient: VmInfraClient,
    private val auditRecorder: AuditRecorder,
) : ExpiringResourceHandler<Vm> {
    override val label: String = "VM"

    override fun findDue(dueBefore: Instant): List<Vm> =
        vmRepository.findAllByStatusInAndExpiresAtLessThanEqualAndDeletedAtIsNull(TARGET_STATUSES, dueBefore)

    override fun load(
        grn: String,
        action: Action,
    ): Vm = loader.load(SystemActor, grn, action, reader)

    override fun suspend(resource: Vm) {
        // 같은 VM의 작업 접수를 한 줄로 세우고, 읽은 뒤 사용자가 바꿨으면 여기서 실패한다
        operationGuard.lock(resource)
        resource.suspend()
        vmRepository.saveAndFlush(resource)
    }

    override fun stop(
        resource: Vm,
        attempt: Int,
    ): StopResult {
        operationGuard.lock(resource)
        if (operationService.hasUnfinished(resource, VmRules.EXCLUSIVE_OPERATIONS)) return StopResult.RETRY
        val state =
            try {
                vmInfraClient.getVm(resource.id)
            } catch (e: RuntimeException) {
                log.warn(e) { "만료 정지한 VM의 전원 상태를 읽지 못해 다음 회차에 다시 본다: vmId=${resource.id}" }
                return StopResult.RETRY
            }
        // 가상화 서버에 VM이 없으면 멈출 것이 없다
        if (state == null || state.power == VmPower.STOPPED) return StopResult.STOPPED

        val action = if (attempt == 0) InfraVmPowerAction.SHUTDOWN else InfraVmPowerAction.STOP
        val operation = operationService.register(OperationType.VM_POWER, resource, SYSTEM_OPERATION_CREATOR)
        val grn = GrnParser.format(resource.owner.id, resource.id)
        auditRecorder.record(SystemActor, AuditEventType.VM_POWER, grn, mapOf("operation_id" to operation.id, "action" to action.wire))
        return try {
            val accepted = vmInfraClient.powerVm(resource.id, action, idempotencyKey = operation.id)
            operationService.attachJob(operation.id, accepted.jobId)
            StopResult.REQUESTED
        } catch (e: RuntimeException) {
            log.warn(e) { "만료 정지한 VM의 전원 끄기를 맡기지 못해 다음 회차에 다시 한다: vmId=${resource.id}, operationId=${operation.id}" }
            operationService.finishWithoutJob(operation.id, STOP_FAILED)
            StopResult.RETRY
        }
    }

    override fun delete(resource: Vm) {
        deletionService.beginExpiryDeletion(resource)
    }

    private companion object {
        val TARGET_STATUSES = setOf(VmStatus.ACTIVE, VmStatus.SUSPENDED, VmStatus.FAILED, VmStatus.DELETING)
        val STOP_FAILED = OperationError("OPERATION_FAILED", "만료된 VM을 끄지 못했습니다. 잠시 뒤 다시 시도합니다.", retryable = true)
    }
}
