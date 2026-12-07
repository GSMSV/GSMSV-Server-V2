package com.gsmsv.api.app.service

import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.SubResourceLoader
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
class AppServiceDeletionPoller(
    private val operationService: OperationService,
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val appServiceCommandService: AppServiceCommandService,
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
                for (operation in operationService.pendingLocal(OperationType.SERVICE_DELETE)) {
                    try {
                        itemTransaction.executeWithoutResult {
                            val loaded =
                                subResourceLoader.load(
                                    SystemActor,
                                    requireNotNull(operation.targetGrn),
                                    Action.DELETE,
                                    appReader,
                                    serviceReader,
                                )
                            appServiceCommandService.finishDeletion(loaded.child)
                            operationService.completeLocal(operation.id)
                        }
                    } catch (e: RuntimeException) {
                        log.error(e) { "서비스 삭제 작업 실패: operationId=${operation.id}" }
                    }
                }
            }
        }
    }

    private companion object {
        const val POLL_LOCK_KEY = 7_770_081L
    }
}
