package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.grn.GrnParser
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
 * 끝나지 않은 DB 복원 operation을 찾아 복원 직전 백업을 남기고 선택한 백업으로 덮어쓴다 (7.12).
 * Infra 작업이 아니라 이 서버가 직접 하는 작업이다.
 *
 * 서버가 여러 대여도 한 대만 돌도록 advisory lock을 잡는다. 단계마다 따로 트랜잭션을 열어
 * 한 단계가 실패해도 그 결과(operation `failed`, DB `active`)는 남긴다.
 */
@Component
@ConditionalOnProperty("gsmsv.operation.job-poll-enabled", havingValue = "true", matchIfMissing = true)
class DatabaseRestorePoller(
    private val operationService: OperationService,
    private val loader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val reader: DatabaseResourceReader,
    private val backupReader: DatabaseBackupResourceReader,
    private val restoreService: DatabaseRestoreService,
    private val backupServiceProvider: ObjectProvider<DatabaseBackupService>,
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
        // 백업 기능이 꺼져 있으면 복원 요청도 받지 않는다 (DatabaseRestoreService.beginRestore)
        val backupService = backupServiceProvider.ifAvailable ?: return
        lockTransaction.executeWithoutResult {
            val locked = jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, POLL_LOCK_KEY)
            if (locked == true) {
                for (operation in operationService.pendingLocal(OperationType.BACKUP_RESTORE)) {
                    try {
                        restore(operation, backupService)
                    } catch (e: RuntimeException) {
                        // 마무리하지 못한 operation은 남겨 다음 폴링에서 다시 한다
                        log.error(e) { "DB 복원 작업 실패: operationId=${operation.id}" }
                    }
                }
            }
        }
    }

    private fun restore(
        operation: Operation,
        backupService: DatabaseBackupService,
    ) {
        val database = inStep { loadDatabase(operation) }
        val preRestoreBackupId = checkNotNull(database.restorePreBackupId) { "복원 중인 DB가 아닙니다: ${database.id}" }
        val error =
            run {
                val backup =
                    try {
                        inStep { loadBackup(operation) }
                    } catch (_: BusinessException) {
                        // 요청 뒤 보관 기간이 지나 백업이 정리됐다. 덮어쓰지 않는다
                        return@run BACKUP_GONE
                    }
                try {
                    inStep { backupService.createPreRestoreBackup(database, preRestoreBackupId) }
                } catch (e: RuntimeException) {
                    log.error { "복원 직전 백업 실패: operationId=${operation.id} 원인=${e::class.simpleName}" }
                    return@run DatabaseRestoreService.PRE_RESTORE_FAILED
                }
                try {
                    inStep { backupService.restore(backup) }
                } catch (e: RuntimeException) {
                    // 비밀번호·주소가 들어갈 수 있는 예외 메시지는 남기지 않는다
                    log.error { "DB 덮어쓰기 실패: operationId=${operation.id} 원인=${e::class.simpleName}" }
                    return@run DatabaseRestoreService.OVERWRITE_FAILED
                }
                null
            }
        inStep { restoreService.finishRestore(loadDatabase(operation), operation.id, error) }
    }

    // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다. operation 대상은 `{DB GRN}/{backup id}`다
    private fun loadDatabase(operation: Operation): Database =
        loader.load(SystemActor, GrnParser.parseSubResource(requireNotNull(operation.targetGrn)).parentGrn, Action.RESTORE_BACKUP, reader)

    private fun loadBackup(operation: Operation): DatabaseBackup =
        subResourceLoader.load(SystemActor, requireNotNull(operation.targetGrn), Action.RESTORE_BACKUP, reader, backupReader).child

    private fun <T> inStep(block: () -> T): T = checkNotNull(stepTransaction.execute { block() })

    private companion object {
        // 앱 삭제(7_770_080)·DB 삭제(7_770_081) 폴러와 다른 키를 쓴다
        const val POLL_LOCK_KEY = 7_770_082L

        val BACKUP_GONE = OperationError("OPERATION_FAILED", "복원할 백업이 보관 기간이 지나 지워졌습니다. 다른 백업을 골라 주세요.", retryable = false)
    }
}
