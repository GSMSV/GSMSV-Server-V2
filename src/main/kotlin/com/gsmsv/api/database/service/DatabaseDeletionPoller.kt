package com.gsmsv.api.database.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

private val log = KotlinLogging.logger {}

/**
 * 끝나지 않은 DB 삭제 operation을 찾아 공유 DB 서버에서 지운다. Infra 작업이 아니라 이 서버가 직접 하는 작업이다.
 *
 * 서버가 여러 대여도 한 대만 돌도록 advisory lock을 잡고, operation마다 따로 트랜잭션을 연다.
 * 실패한 operation은 끝내지 않고 남겨 다음 폴링에서 다시 한다.
 */
@Component
@ConditionalOnProperty("gsmsv.operation.job-poll-enabled", havingValue = "true", matchIfMissing = true)
class DatabaseDeletionPoller(
    private val operationService: OperationService,
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val deletionService: DatabaseDeletionService,
    private val jdbcTemplate: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) {
    private val lockTransaction = TransactionTemplate(transactionManager)
    private val itemTransaction =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    @Scheduled(fixedDelayString = "\${gsmsv.operation.job-poll-interval:PT2S}")
    fun poll() {
        lockTransaction.executeWithoutResult {
            val locked = jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, POLL_LOCK_KEY)
            if (locked == true) {
                for (operation in operationService.pendingLocal(OperationType.DATABASE_DELETE)) {
                    try {
                        itemTransaction.executeWithoutResult {
                            // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
                            val database = loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.DELETE, reader)
                            deletionService.finishDeletion(database)
                            operationService.completeLocal(operation.id)
                        }
                    } catch (e: RuntimeException) {
                        log.error(e) { "DB 삭제 작업 실패: operationId=${operation.id}" }
                    }
                }
            }
        }
    }

    private companion object {
        // 앱 삭제 폴러(7_770_080)와 다른 키를 쓴다
        const val POLL_LOCK_KEY = 7_770_081L
    }
}
