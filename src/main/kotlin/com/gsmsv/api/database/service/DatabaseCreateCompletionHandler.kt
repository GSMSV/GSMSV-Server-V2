package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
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
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

private val log = KotlinLogging.logger {}

/**
 * DB 발급 작업(`db.create`)이 끝나면 DB를 `active` 또는 `failed`로 바꾸고 소유자에게 알린다 (#223).
 *
 * 알림은 커밋된 뒤 보낸다. 실패면 공유 DB 서버에 남았을 수 있는 database·계정을 지운다. 실패·중단된 작업이 아무도 지우지 못하는 고아를 남기지 않게 하려는 것이다.
 * operation 상태를 바꾸는 트랜잭션 안에서 불리므로, 예외를 던지면 operation 마무리도 함께 되돌아간다.
 */
@Component
class DatabaseCreateCompletionHandler(
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val databaseRepository: DatabaseRepository,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
    private val notificationSender: NotificationSender,
    transactionManager: PlatformTransactionManager,
) : OperationCompletionHandler {
    private val notificationTransaction =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    override val types: Set<OperationType> = setOf(OperationType.DATABASE_CREATE)

    override fun onFinished(operation: Operation) {
        // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
        val database =
            try {
                loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.VIEW, reader)
            } catch (e: BusinessException) {
                log.warn { "끝난 DB 발급의 대상 DB가 없다: operationId=${operation.id}, code=${e.errorCode}" }
                return
            }
        if (database.status != DatabaseStatus.CREATING) return

        val resource = NotificationResource(grn = requireNotNull(operation.targetGrn), name = database.name)
        if (operation.status == OperationStatus.SUCCEEDED) {
            database.markActive()
            databaseRepository.saveAndFlush(database)
            notify(
                database.owner,
                NotificationMessage(NotificationCategory.RESOURCE_CREATED, "DB를 만들었습니다", "접속 정보를 확인하고 바로 사용할 수 있습니다.", resource),
            )
        } else {
            database.markFailed()
            databaseRepository.saveAndFlush(database)
            dropQuietly(database.id)
            notify(
                database.owner,
                NotificationMessage(NotificationCategory.RESOURCE_FAILED, "DB를 만들지 못했습니다", "잠시 뒤 다시 만들어 주세요.", resource),
            )
        }
    }

    private fun dropQuietly(databaseId: String) {
        try {
            provisionerProvider.ifAvailable?.drop(databaseId)
        } catch (e: RuntimeException) {
            // 실패 기록은 되돌리지 않는다. 남은 database는 직접 정리한다
            log.error { "만들다 만 database를 정리하지 못했습니다. 직접 정리가 필요합니다. db=$databaseId 원인=${e::class.simpleName}" }
        }
    }

    /**
     * operation을 마무리하는 트랜잭션이 커밋된 뒤 따로 보낸다. 같은 트랜잭션에서 보내면 알림 저장이 실패할 때
     * 예외를 잡아도 트랜잭션이 rollback-only가 되어 작업 결과까지 되돌아간다 (#172 리뷰).
     */
    private fun notify(
        owner: Owner,
        message: NotificationMessage,
    ) {
        val send = {
            try {
                // 커밋 뒤에는 끝난 트랜잭션에 끼지 않도록 새 트랜잭션을 연다
                notificationTransaction.executeWithoutResult { notificationSender.send(owner, message) }
            } catch (e: RuntimeException) {
                // 알림이 실패해도 작업 결과는 되돌리지 않는다
                log.warn { "DB 발급 알림을 보내지 못했습니다. 원인=${e::class.simpleName}" }
            }
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send()
            return
        }
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() {
                    send()
                }
            },
        )
    }
}
