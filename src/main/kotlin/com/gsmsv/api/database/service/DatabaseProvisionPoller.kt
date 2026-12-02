package com.gsmsv.api.database.service

import com.gsmsv.api.database.crypto.DatabasePasswordCipher
import com.gsmsv.api.database.crypto.DatabasePasswordGenerator
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationResource
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

private val log = KotlinLogging.logger {}

/**
 * 끝나지 않은 DB 발급 operation(`db.create`)을 찾아 공유 DB 서버에 database와 계정을 만든다 (7.2·7.3).
 * Infra 작업이 아니라 이 서버가 직접 하는 작업이다.
 *
 * 서버가 여러 대여도 한 대만 돌도록 advisory lock을 잡는다. 공유 DB 서버를 기다리는 동안 앱 DB 커넥션을 잡지 않도록
 * 만드는 일은 트랜잭션 밖에서 하고, 앞뒤 기록만 짧은 트랜잭션으로 한다. 결과를 남기지 못한 operation은 끝내지 않고 남겨
 * 다음 폴링에서 처음부터 다시 한다. 그래서 재시작·배포로 끊겨도 `creating`에 묶이지 않는다.
 *
 * 비밀번호는 저장하지 않고 시도마다 새로 만들어, 계정을 만든 뒤에만 암호화해 저장한다.
 * 알림은 기록이 끝난 뒤 보내 알림 실패가 결과를 되돌리지 못하게 한다.
 */
@Component
@ConditionalOnProperty("gsmsv.operation.job-poll-enabled", havingValue = "true", matchIfMissing = true)
class DatabaseProvisionPoller(
    private val operationService: OperationService,
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val databaseRepository: DatabaseRepository,
    private val cipherProvider: ObjectProvider<DatabasePasswordCipher>,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
    private val notificationSender: NotificationSender,
    private val jdbcTemplate: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) {
    private val lockTransaction = TransactionTemplate(transactionManager)
    private val stepTransaction =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    @Scheduled(fixedDelayString = "\${gsmsv.operation.job-poll-interval:PT2S}")
    fun poll() {
        lockTransaction.executeWithoutResult {
            val locked = jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, POLL_LOCK_KEY)
            if (locked == true) {
                for (operation in operationService.pendingLocal(OperationType.DATABASE_CREATE)) {
                    try {
                        provision(operation)
                    } catch (e: RuntimeException) {
                        // 마무리하지 못한 operation은 남겨 다음 폴링에서 다시 한다
                        log.error { "DB 발급 작업 실패: operationId=${operation.id} 원인=${e::class.simpleName}" }
                    }
                }
            }
        }
    }

    private fun provision(operation: Operation) {
        val database = inStep { loadDatabase(operation) }
        // 이전 시도가 결과를 남긴 뒤 operation만 못 끝냈다
        if (database.status != DatabaseStatus.CREATING) {
            inStep { operationService.finishWithoutJob(operation.id, if (database.status == DatabaseStatus.ACTIVE) null else FAILED) }
            return
        }
        val created =
            try {
                create(operation)
                true
            } catch (e: RuntimeException) {
                // 접속 주소나 비밀번호가 메시지에 섞일 수 있어 원인 종류만 남긴다
                log.error { "DB 만들기 실패: operationId=${operation.id} 원인=${e::class.simpleName}" }
                inStep {
                    val current = loadDatabase(operation)
                    if (current.status == DatabaseStatus.CREATING) {
                        current.markFailed()
                        databaseRepository.saveAndFlush(current)
                    }
                    operationService.finishWithoutJob(operation.id, FAILED)
                }
                false
            }
        if (created) {
            notify(database, NotificationCategory.RESOURCE_CREATED, "DB를 만들었습니다", "접속 정보를 확인하고 바로 사용할 수 있습니다.")
        } else {
            notify(database, NotificationCategory.RESOURCE_FAILED, "DB를 만들지 못했습니다", "잠시 뒤 다시 만들어 주세요.")
        }
    }

    /** 공유 DB 서버에 만들고 성공을 기록한다. 기록하지 못하면 만든 것을 지우고 예외를 다시 던진다 */
    private fun create(operation: Operation) {
        val provisioner = provisionerProvider.requireAvailable()
        val cipher = checkNotNull(cipherProvider.ifAvailable) { "DB 비밀번호 암호화 키가 설정되지 않았습니다." }
        val database = inStep { loadDatabase(operation) }
        val password = DatabasePasswordGenerator.generate()
        val encrypted = cipher.encrypt(password)
        // 앞선 시도가 만들고 기록 전에 끊겼을 수 있다. 아직 아무도 쓰지 않은 database라 지우고 처음부터 만든다
        provisioner.drop(database.id)
        provisioner.create(database.id, password, database.maxConnections)
        try {
            inStep {
                val current = loadDatabase(operation)
                current.changePassword(encrypted)
                current.markActive()
                databaseRepository.saveAndFlush(current)
                operationService.finishWithoutJob(operation.id, null)
            }
        } catch (e: RuntimeException) {
            // 기록하지 못한 database와 계정은 아무도 지우지 못하는 고아가 되므로 남기지 않는다
            dropQuietly(provisioner, database.id)
            throw e
        }
    }

    // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다. 행은 매 단계 새로 읽어 분리된 엔티티를 저장하지 않는다
    private fun loadDatabase(operation: Operation): Database = loader.load(SystemActor, operation.targetGrn, Action.VIEW, reader)

    private fun dropQuietly(
        provisioner: SharedDatabaseProvisioner,
        databaseId: String,
    ) {
        try {
            provisioner.drop(databaseId)
        } catch (e: RuntimeException) {
            log.error { "만들다 만 database를 정리하지 못했습니다. 직접 정리가 필요합니다. db=$databaseId 원인=${e::class.simpleName}" }
        }
    }

    private fun notify(
        database: Database,
        category: NotificationCategory,
        title: String,
        body: String,
    ) {
        try {
            val grn = GrnParser.format(database.owner.id, database.id)
            notificationSender.send(database.owner, NotificationMessage(category, title, body, NotificationResource(grn, database.name)))
        } catch (e: RuntimeException) {
            // 알림이 실패해도 작업 결과는 바꾸지 않는다
            log.warn { "DB 발급 알림을 보내지 못했습니다. db=${database.id} 원인=${e::class.simpleName}" }
        }
    }

    private fun <T> inStep(block: () -> T): T = checkNotNull(stepTransaction.execute { block() })

    private companion object {
        // 앱 삭제(7_770_080)·DB 삭제(7_770_081)·DB 복원(7_770_082) 폴러와 다른 키를 쓴다
        const val POLL_LOCK_KEY = 7_770_083L

        val FAILED = OperationError("UPSTREAM_UNAVAILABLE", "DB를 만들지 못했습니다. 잠시 뒤 다시 만들어 주세요.", retryable = true)
    }
}
