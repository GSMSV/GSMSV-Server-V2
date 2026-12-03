package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.DatabaseStatus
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
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component

private val log = KotlinLogging.logger {}

/**
 * DB 삭제 작업(`db.delete`)이 실패로 끝나면 소유자에게 알린다 (#231). DB는 `deleting`에 그대로 두어 다시 지울 수 있게 한다.
 * 성공 알림은 [DatabaseDeletionService.finishDeletion]이 삭제 표시와 함께 보낸다.
 */
@Component
class DatabaseDeleteCompletionHandler(
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val notificationSender: NotificationSender,
) : OperationCompletionHandler {
    override val types: Set<OperationType> = setOf(OperationType.DATABASE_DELETE)

    override fun onFinished(operation: Operation) {
        if (operation.status != OperationStatus.FAILED) return
        // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
        val database =
            try {
                loader.load(SystemActor, operation.targetGrn, Action.DELETE, reader)
            } catch (e: BusinessException) {
                log.warn { "실패한 DB 삭제의 대상 DB가 없다: operationId=${operation.id}, code=${e.errorCode}" }
                return
            }
        if (database.status != DatabaseStatus.DELETING) return

        notificationSender.send(
            database.owner,
            NotificationMessage(
                NotificationCategory.RESOURCE_FAILED,
                "DB를 삭제하지 못했습니다",
                "${database.name} DB를 삭제하지 못했습니다. 잠시 뒤 다시 삭제해 주세요.",
                NotificationResource(grn = operation.targetGrn, name = database.name),
            ),
        )
    }
}
