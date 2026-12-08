package com.gsmsv.api.database.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.dto.DatabaseOperationResource
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationResource
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.temporal.ChronoUnit

/**
 * DB 삭제 (7.8). 요청은 `deleting`으로 바꾸고 operation을 등록해 202로 답하고,
 * 공유 DB 서버의 database·계정은 [DatabaseDeletionPoller]가 [finishDeletion]으로 지운다.
 *
 * 행은 지우지 않고 삭제 표시만 남긴다. 백업 파일은 삭제 뒤 보관 기간 동안 남는다 ([DatabaseBackupService.deleteExpired]).
 */
@Service
class DatabaseDeletionService(
    private val databaseRepository: DatabaseRepository,
    private val advisoryLock: AdvisoryLock,
    private val operationService: OperationService,
    private val auditRecorder: AuditRecorder,
    private val notificationSender: NotificationSender,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** [database]는 `Action.DELETE`로 로더를 통과한 값이다. 확인 헤더는 퍼센트 인코딩된 값 그대로 받는다 */
    @Transactional
    fun beginDeletion(
        actor: Actor,
        database: Database,
        confirmName: String?,
        requestedBy: String,
    ): OperationAcceptedResponse<DatabaseOperationResource> {
        ConfirmationHeaders.requireName(confirmName, database.name)
        return begin(actor, database, requestedBy)
    }

    /**
     * 만료 유예가 끝난 DB를 지운다 (Contracts-V2 기능별 정책 8번). 사용자 삭제와 같은 작업이고 확인 헤더만 보지 않는다.
     * [database]는 `SYSTEM`이 `Action.EXPIRE_DELETE`로 로더를 통과한 값이다
     */
    @Transactional
    fun beginExpiryDeletion(database: Database) {
        begin(SystemActor, database, SYSTEM_OPERATION_CREATOR)
    }

    private fun begin(
        actor: Actor,
        database: Database,
        requestedBy: String,
    ): OperationAcceptedResponse<DatabaseOperationResource> {
        // 전용형 서버 삭제는 2차다
        if (database.isolation == DatabaseIsolation.DEDICATED) throw BusinessException(ErrorCode.NOT_SUPPORTED_FOR_DEDICATED)
        // 만드는 중인 DB는 만들기가 끝난 뒤 다시 지워야 한다
        if (!database.canStartDeleting) throw BusinessException(ErrorCode.CONFLICT)
        if (database.status == DatabaseStatus.DELETING) {
            // 지난 삭제가 실패로 끝나 deleting에 남은 DB만 다시 지운다. 삭제 작업이 진행 중이면 409다 (#231)
            // 상태가 그대로라 @Version이 동시 요청을 막지 못하므로, 소유자 잠금을 잡은 뒤 진행 중인 작업을 본다
            val ownerType = if (database.owner is Owner.User) Database.OwnerType.USER else Database.OwnerType.TEAM
            advisoryLock.lock("database:quota:${ownerType.name}:${database.owner.id}")
            if (operationService.hasUnfinished(database, setOf(OperationType.DATABASE_DELETE))) throw BusinessException(ErrorCode.CONFLICT)
        }
        // 연결이 없으면 작업이 끝날 수 없어 DB가 deleting에 묶인다. 상태를 바꾸기 전에 실패시킨다
        provisionerProvider.requireAvailable()

        database.startDeleting()
        // 동시 변경과 충돌하면 operation을 만들기 전에 여기서 실패한다
        databaseRepository.saveAndFlush(database)
        val operation = operationService.register(OperationType.DATABASE_DELETE, database, requestedBy)
        val grn = grnOf(database)
        auditRecorder.record(actor, AuditEventType.DATABASE_DELETE, grn, mapOf("operation_id" to operation.id))
        return OperationAcceptedResponse.of(operation, DatabaseOperationResource(grn, database.status.name.lowercase()))
    }

    /**
     * 공유 DB 서버에서 database·계정을 지우고 삭제 표시를 남긴다.
     *
     * 공유 DB 서버는 이 트랜잭션에 묶이지 않으므로 삭제 표시와 알림을 먼저 내보내고(`saveAndFlush`) 서버 삭제를 마지막에 한다.
     * 서버 삭제 뒤에는 실패할 일이 커밋만 남는다. 서버 삭제가 실패하면 트랜잭션이 되돌아가 `deleting`으로 남고,
     * 다음 폴링에서 다시 한다 (`drop`은 이미 없어도 성공한다).
     */
    @Transactional
    fun finishDeletion(database: Database) {
        val provisioner = provisionerProvider.requireAvailable()
        database.markDeleted(clock.instant().truncatedTo(ChronoUnit.MICROS))
        notificationSender.send(
            database.owner,
            NotificationMessage(
                NotificationCategory.DELETED,
                "DB를 삭제했습니다",
                "${database.name} DB를 삭제했습니다.",
                NotificationResource(grnOf(database), database.name),
            ),
        )
        databaseRepository.saveAndFlush(database)
        provisioner.drop(database.id)
    }

    private fun grnOf(database: Database) = GrnParser.format(database.owner.id, database.id)
}
