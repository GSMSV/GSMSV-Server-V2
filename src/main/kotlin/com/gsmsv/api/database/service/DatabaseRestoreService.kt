package com.gsmsv.api.database.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.dto.DatabaseOperationResource
import com.gsmsv.api.database.dto.PreRestoreBackupRef
import com.gsmsv.api.database.dto.RestoreOperationResponse
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationRefResponse
import com.gsmsv.api.operation.service.OperationService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/**
 * DB 백업에서 복원 (7.12). 요청은 `restoring`으로 바꾸고 operation을 등록해 202로 답하고,
 * 복원 직전 백업과 덮어쓰기는 [DatabaseRestorePoller]가 한다. 로더가 돌려준 자원을 받으므로 권한 판단은 끝난 상태다.
 *
 * 백업 기능을 켰을 때만 [DatabaseBackupService] 빈이 있다 (`DatabaseBackupConfig`).
 */
@Service
class DatabaseRestoreService(
    private val databaseRepository: DatabaseRepository,
    private val operationService: OperationService,
    private val auditRecorder: AuditRecorder,
    private val backupServiceProvider: ObjectProvider<DatabaseBackupService>,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * [loaded]는 `Action.RESTORE_BACKUP`으로 하위 자원 로더를 통과한 값이다.
     * 복원 직전 백업 id는 여기서 정해 응답에 싣고, 덤프는 작업에서 이 id로 남긴다.
     *
     * @throws BusinessException 확인 이름이 다르면 400 `CONFIRMATION_MISMATCH`, 보관 기간이 지난 백업이면 404,
     *   사용 중이 아니거나 이미 복원 중인 DB면 409 `CONFLICT`
     */
    @Transactional
    fun beginRestore(
        actor: Actor,
        loaded: LoadedSubResource<Database, DatabaseBackup>,
        confirmName: String,
        requestedBy: String,
    ): RestoreOperationResponse {
        val (database, backup) = loaded
        // 응답에 기대값을 싣지 않는다. 요청자가 모르는 자원 정보가 새면 안 된다
        if (confirmName != database.name) {
            throw BusinessException(ErrorCode.CONFIRMATION_MISMATCH, mapOf("field" to "confirm_name"))
        }
        // 목록(7.10)에 없는 백업은 복원할 수 없다
        if (backup.isExpiredAt(clock.instant())) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        // 만드는 중·삭제 중·정지·실패한 DB와 이미 복원 중인 DB는 409다
        if (database.status != DatabaseStatus.ACTIVE) throw BusinessException(ErrorCode.CONFLICT)
        // 백업 기능이 없으면 작업이 끝날 수 없어 DB가 restoring에 묶인다. 상태를 바꾸기 전에 실패시킨다
        checkNotNull(backupServiceProvider.ifAvailable) { "백업 기능(gsmsv.database.backup.directory)이 설정되지 않았습니다." }

        val preRestoreBackupId = IdGenerator.subResourceId(SubResourceType.BACKUP)
        database.startRestoring(preRestoreBackupId)
        // 동시 변경과 충돌하면 operation을 만들기 전에 여기서 실패한다
        databaseRepository.saveAndFlush(database)
        val operation = operationService.register(OperationType.BACKUP_RESTORE, database, backup, requestedBy)
        val grn = GrnParser.format(database.owner.id, database.id)
        auditRecorder.record(
            actor,
            AuditEventType.DATABASE_BACKUP_RESTORE,
            GrnParser.formatSubResource(database.owner.id, database.id, backup.id),
            mapOf("operation_id" to operation.id, "pre_restore_backup_id" to preRestoreBackupId),
        )
        return RestoreOperationResponse(
            operation = OperationRefResponse.from(operation),
            resource = DatabaseOperationResource(grn, database.status.name.lowercase()),
            preRestoreBackup = PreRestoreBackupRef(preRestoreBackupId),
        )
    }

    /** 복원 작업을 마무리한다. [error]가 없으면 성공이다. 성공·실패와 관계없이 DB는 사용 중으로 돌아간다 */
    @Transactional
    fun finishRestore(
        database: Database,
        operationId: String,
        error: OperationError?,
    ) {
        database.finishRestoring()
        databaseRepository.saveAndFlush(database)
        operationService.finishWithoutJob(operationId, error)
    }

    companion object {
        /** 복원 직전 백업을 못 남겼다. 덮어쓰지 않았으므로 데이터는 그대로다 */
        val PRE_RESTORE_FAILED =
            OperationError("OPERATION_FAILED", "복원 직전 백업을 남기지 못해 복원하지 않았습니다. 잠시 뒤 다시 시도해 주세요.", retryable = true)

        /** 덮어쓰는 도중 실패했다. 데이터가 일부만 바뀌었을 수 있다 */
        val OVERWRITE_FAILED =
            OperationError(
                "OPERATION_FAILED",
                "복원하지 못했습니다. 데이터가 일부만 바뀌었을 수 있으니 복원 직전 백업으로 다시 복원해 주세요.",
                retryable = false,
            )
    }
}
