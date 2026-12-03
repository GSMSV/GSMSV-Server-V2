package com.gsmsv.api.app.service

import com.gsmsv.api.app.repository.AppResourceReader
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

@Component
@ConditionalOnProperty("gsmsv.operation.job-poll-enabled", havingValue = "true", matchIfMissing = true)
class AppDeletionPoller(
    private val operationService: OperationService,
    private val loader: ServiceResourceLoader,
    private val reader: AppResourceReader,
    private val appCommandService: AppCommandService,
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
                for (operation in operationService.pendingLocal(OperationType.APP_DELETE)) {
                    try {
                        itemTransaction.executeWithoutResult {
                            val app = loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.DELETE, reader)
                            appCommandService.finishDeletion(app)
                            operationService.completeLocal(operation.id)
                        }
                    } catch (e: RuntimeException) {
                        log.error(e) { "앱 삭제 작업 실패: operationId=${operation.id}" }
                    }
                }
            }
        }
    }

    private companion object {
        const val POLL_LOCK_KEY = 7_770_080L
    }
}
