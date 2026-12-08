package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.FirewallRuleService
import com.gsmsv.api.network.service.PortForwardService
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
import java.time.Clock

private val log = KotlinLogging.logger {}

/**
 * VM 지우기 작업이 끝나면 성공은 `deleted`로 남기고 HTTPS 도메인·포트포워딩 기록을 지운다. 실패는 `deleting`에 그대로 두어 다시 지울 수 있게 한다.
 *
 * 끝난 결과를 알린다. 팀 VM은 [NotificationSender]가 팀원 전원에게, 개인 VM은 소유자에게 보낸다.
 * `deleted` VM은 한도 합계에서 빠진다 ([VmService]).
 */
@Component
class VmDeleteCompletionHandler(
    private val loader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val domainService: DomainService,
    private val portForwardService: PortForwardService,
    private val firewallRuleService: FirewallRuleService,
    private val notificationSender: NotificationSender,
    private val clock: Clock = Clock.systemUTC(),
) : OperationCompletionHandler {
    override val types: Set<OperationType> = setOf(OperationType.VM_DELETE)

    override fun onFinished(operation: Operation) {
        // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
        val vm =
            try {
                loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.DELETE, vmReader)
            } catch (e: BusinessException) {
                log.warn { "끝난 VM 지우기의 대상 VM이 없다: operationId=${operation.id}, code=${e.errorCode}" }
                return
            }
        if (vm.status != VmStatus.DELETING) return

        val resource = NotificationResource(grn = requireNotNull(operation.targetGrn), name = vm.name)
        if (operation.status == OperationStatus.SUCCEEDED) {
            vm.markDeleted(clock.instant())
            // 서브도메인·외부 포트를 다시 쓸 수 있게 기록을 지운다. 라우트·포트 룰은 삭제를 맡기기 전에 이미 회수했다
            domainService.removeAllOf(vm)
            portForwardService.removeAllOf(vm)
            // 방화벽은 가상화 서버에서 VM과 함께 사라지므로 Go에 따로 보내지 않고 기록만 지운다
            firewallRuleService.removeAllOf(vm)
            notificationSender.send(
                vm.owner,
                NotificationMessage(NotificationCategory.DELETED, "VM을 삭제했습니다", "${vm.name} VM을 삭제했습니다.", resource),
            )
        } else {
            notificationSender.send(
                vm.owner,
                NotificationMessage(
                    NotificationCategory.RESOURCE_FAILED,
                    "VM을 삭제하지 못했습니다",
                    "${vm.name} VM을 삭제하지 못했습니다. 잠시 뒤 다시 삭제해 주세요.",
                    resource,
                ),
            )
        }
    }
}
