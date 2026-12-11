package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationResource
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationStatus
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationCompletionHandler
import com.gsmsv.api.vm.domain.VmStatus
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component

private val log = KotlinLogging.logger {}

/**
 * VM 만들기 작업이 끝나면 VM을 `active` 또는 `failed`로 바꾸고 소유자에게 알린다.
 *
 * 팀 VM이면 [NotificationSender]가 팀원 전원에게 보낸다. 관리자는 팀원이 아니라 받지 않는다 (21번).
 * `failed` VM은 한도 합계에서 빠진다 ([VmService]).
 */
@Component
class VmCreateCompletionHandler(
    private val loader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val notificationSender: NotificationSender,
) : OperationCompletionHandler {
    override val types: Set<OperationType> = setOf(OperationType.VM_CREATE)

    override fun onFinished(operation: Operation) {
        // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
        val vm =
            try {
                loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.UPDATE, vmReader)
            } catch (e: BusinessException) {
                // 만드는 사이 지워진 VM이면 맞출 상태가 없다. 예외를 던지면 operation 마무리까지 되돌아가므로 넘어간다
                log.warn { "끝난 VM 만들기의 대상 VM이 없다: operationId=${operation.id}, code=${e.errorCode}" }
                return
            }
        if (vm.status != VmStatus.CREATING) return

        val resource = NotificationResource(grn = requireNotNull(operation.targetGrn), name = vm.name)
        if (operation.status == OperationStatus.SUCCEEDED) {
            vm.markActive()
            notificationSender.send(
                vm.owner,
                NotificationMessage(NotificationCategory.RESOURCE_CREATED, "VM을 만들었습니다", "${vm.name} VM을 쓸 수 있습니다.", resource),
            )
        } else {
            vm.markFailed()
            notificationSender.send(
                vm.owner,
                NotificationMessage(
                    NotificationCategory.RESOURCE_FAILED,
                    "VM을 만들지 못했습니다",
                    "${vm.name} VM을 만들지 못했습니다. 이 VM을 지우고 다시 만들어 주세요.",
                    resource,
                ),
            )
        }
    }
}
