package com.gsmsv.api.database.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.operation.config.OperationProperties
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationError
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
import java.time.Clock

private val log = KotlinLogging.logger {}

/**
 * 끝나지 않은 DB 삭제 operation을 찾아 공유 DB 서버에서 지운다. Infra 작업이 아니라 이 서버가 직접 하는 작업이다.
 *
 * 서버가 여러 대여도 한 대만 돌도록 advisory lock을 잡고, operation마다 따로 트랜잭션을 연다.
 * 실패한 operation은 다음 폴링에서 다시 하되, 등록 뒤 [OperationProperties.localTimeout]이 지나면 실패로 마무리한다 (#231).
 * 로더가 대상을 돌려주지 않으면 다시 해도 같으므로 바로 마무리한다. 실패로 끝난 DB는 `deleting`에 남고 사용자가 다시 지울 수 있다.
 */
@Component
@ConditionalOnProperty("gsmsv.operation.job-poll-enabled", havingValue = "true", matchIfMissing = true)
class DatabaseDeletionPoller(
    private val operationService: OperationService,
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val deletionService: DatabaseDeletionService,
    private val properties: OperationProperties,
    private val jdbcTemplate: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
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
                    process(operation)
                }
            }
        }
    }

    private fun process(operation: Operation) {
        try {
            itemTransaction.executeWithoutResult {
                // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
                val database = loadTarget(operation)
                deletionService.finishDeletion(database)
                operationService.completeLocal(operation.id)
            }
        } catch (e: TargetMissing) {
            log.warn { "DB 삭제 대상을 찾지 못해 실패로 마무리한다: operationId=${operation.id}, code=${e.code}" }
            fail(operation, TARGET_MISSING)
        } catch (e: RuntimeException) {
            log.error(e) { "DB 삭제 작업 실패: operationId=${operation.id}" }
            if (!clock.instant().isBefore(operation.createdAt.plus(properties.localTimeout))) fail(operation, TIMED_OUT)
        }
    }

    // 로더가 대상을 돌려주지 않으면(이미 삭제 표시됨, GRN 불일치 등) 다시 해도 같으므로 다른 실패와 구분한다
    private fun loadTarget(operation: Operation) =
        try {
            loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.DELETE, reader)
        } catch (e: BusinessException) {
            throw TargetMissing(e.errorCode)
        }

    private fun fail(
        operation: Operation,
        error: OperationError,
    ) {
        try {
            itemTransaction.executeWithoutResult { operationService.failLocal(operation.id, error) }
        } catch (e: RuntimeException) {
            // 마무리하지 못하면 다음 폴링에서 다시 한다
            log.error(e) { "DB 삭제 작업을 실패로 마무리하지 못했다: operationId=${operation.id}" }
        }
    }

    private class TargetMissing(
        val code: ErrorCode,
    ) : RuntimeException()

    private companion object {
        // 앱 삭제 폴러(7_770_080)와 다른 키를 쓴다
        const val POLL_LOCK_KEY = 7_770_081L

        val TIMED_OUT = OperationError("OPERATION_FAILED", "DB를 삭제하지 못했습니다. 잠시 뒤 다시 삭제해 주세요.", retryable = true)
        val TARGET_MISSING = OperationError("OPERATION_FAILED", "삭제할 DB를 찾지 못했습니다.", retryable = false)
    }
}
