package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationResource
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationStatus
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationCompletionHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component

private val log = KotlinLogging.logger {}

/**
 * 사양 변경 작업이 끝나면 성공·실패와 관계없이 가상화 서버가 보고한 실제 사양으로 VM을 맞춘다 (Internal 13.4).
 *
 * Infra는 실패해도 바꾼 값을 되돌리지 않는다. 디스크를 먼저 늘리므로 "디스크만 늘어난 채 실패"가 있을 수 있어,
 * 요청한 값이 아니라 실제 값을 저장한다. 실패하면 소유자에게 알린다.
 *
 * 실제 상태를 읽지 못하면 예외로 operation 마무리까지 되돌려 다음 폴링에서 다시 한다.
 */
@Component
class VmResizeCompletionHandler(
    private val loader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val vmInfraClient: VmInfraClient,
    private val notificationSender: NotificationSender,
) : OperationCompletionHandler {
    override val types: Set<OperationType> = setOf(OperationType.VM_RESIZE)

    override fun onFinished(operation: Operation) {
        // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
        val vm =
            try {
                loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.RESIZE, vmReader)
            } catch (e: BusinessException) {
                log.warn { "끝난 VM 사양 변경의 대상 VM이 없다: operationId=${operation.id}, code=${e.errorCode}" }
                return
            }

        val actual = vmInfraClient.getVm(vm.id)
        if (actual == null) {
            // 가상화 서버에 VM이 없으면 맞출 값이 없다. 접수한 목표 값만 지워 한도를 풀어 준다
            log.warn { "사양 변경이 끝났는데 가상화 서버에 VM이 없다: operationId=${operation.id}, vmId=${vm.id}" }
            vm.clearPendingSpec()
        } else {
            // 칸 이름은 _gb지만 값은 GiB다. MiB가 1 GiB로 나누어떨어지지 않으면 한도를 넉넉히 세도록 올린다
            vm.applySpec(actual.vcpu, Math.ceilDiv(actual.memoryMb, MIB_PER_GIB), actual.ssdGb)
        }

        if (operation.status != OperationStatus.SUCCEEDED) {
            notificationSender.send(
                vm.owner,
                NotificationMessage(
                    NotificationCategory.RESOURCE_FAILED,
                    "VM 사양을 바꾸지 못했습니다",
                    "${vm.name} VM의 사양을 바꾸지 못했습니다. 상세 화면에서 지금 사양을 확인해 주세요.",
                    NotificationResource(grn = requireNotNull(operation.targetGrn), name = vm.name),
                ),
            )
        }
    }

    private companion object {
        const val MIB_PER_GIB = 1024
    }
}
