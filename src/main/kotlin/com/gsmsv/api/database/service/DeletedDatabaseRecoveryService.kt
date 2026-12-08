package com.gsmsv.api.database.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.config.DatabaseBackupProperties
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.dto.DatabaseOperationResource
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.service.UserService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 삭제된 DB를 백업에서 되살린다 (11.12, 관리자 전용).
 *
 * 되살린 DB는 새 id를 받는다. 같은 id(같은 접속 정보)를 다시 쓸 수 있는지는 계약이 아직 정하지 않았다 (23번 「삭제된 자원의 행」).
 * 요청은 `creating` DB와 `db.create` operation을 저장해 202로 답하고, [DatabaseProvisionPoller]가 database·계정을 만든 뒤
 * [fillFromBackup]으로 백업을 넣는다. 백업을 넣지 못하면 발급 실패와 같게 끝나고 만든 database는 지워진다.
 */
@Service
class DeletedDatabaseRecoveryService(
    private val databaseRepository: DatabaseRepository,
    private val operationService: OperationService,
    private val auditRecorder: AuditRecorder,
    private val userService: UserService,
    private val teamService: TeamService,
    private val teamLoader: TeamLoader,
    private val subResourceLoader: SubResourceLoader,
    private val deletedReader: DeletedDatabaseResourceReader,
    private val backupReader: DatabaseBackupResourceReader,
    private val backupServiceProvider: ObjectProvider<DatabaseBackupService>,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
    private val backupProperties: DatabaseBackupProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * [loaded]는 `Action.ADMIN_RECOVER_DATABASE`로 [DeletedDatabaseResourceReader]를 넘겨 하위 자원 로더를 통과한 값이다.
     * [targetTeam]은 `owner`로 팀을 보냈을 때 팀 로더가 돌려준 팀, [targetUserId]는 사용자를 보냈을 때 형식 검사를 마친 id다.
     *
     * @throws BusinessException 삭제 뒤 보관 기간이 지났거나 보낸 사용자가 없으면 404, `owner`가 필요한데 없거나
     *   원래 소유자가 있는데 다른 소유자를 보내면 400 `VALIDATION_FAILED`, 승인되지 않은 팀이면 403 `TEAM_NOT_APPROVED`
     */
    @Transactional
    fun beginRecovery(
        actor: Actor,
        loaded: LoadedSubResource<Database, DatabaseBackup>,
        targetTeam: Team?,
        targetUserId: String?,
        requestedBy: String,
    ): OperationAcceptedResponse<DatabaseOperationResource> {
        val (deleted, backup) = loaded
        val deletedAt = checkNotNull(deleted.deletedAt) { "삭제되지 않은 DB입니다: ${deleted.id}" }
        // 삭제 뒤 보관 기간 안의 백업만 쓴다. 정리 작업이 아직 지우지 않았어도 기간이 지났으면 없는 것으로 본다
        if (!clock.instant().isBefore(deletedAt.plus(retention()))) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        // 백업은 공유형만 만든다
        if (deleted.isolation == DatabaseIsolation.DEDICATED) throw BusinessException(ErrorCode.NOT_SUPPORTED_FOR_DEDICATED)
        // 기능이 꺼져 있으면 작업이 끝날 수 없다. DB를 저장하기 전에 실패시킨다
        checkNotNull(backupServiceProvider.ifAvailable) { "백업 기능(gsmsv.database.backup.directory)이 설정되지 않았습니다." }
        provisionerProvider.requireAvailable()

        val owner = resolveOwner(actor, deleted.owner, targetTeam, targetUserId)
        val lifetime = lifetimeOf(owner)
        val recovered =
            Database.create(
                id = IdGenerator.resourceId(ResourceType.DATABASE),
                name = deleted.name,
                owner = owner,
                engine = deleted.engine,
                createdBy = requestedBy,
                expiresAt = Instant.now(clock).plus(lifetime),
                recoveredFrom = GrnParser.formatSubResource(deleted.owner.id, deleted.id, backup.id),
            )
        databaseRepository.save(recovered)
        val operation = operationService.register(OperationType.DATABASE_CREATE, recovered, requestedBy)
        val recoveredGrn = GrnParser.format(owner.id, recovered.id)
        val details =
            buildMap {
                put("operation_id", operation.id)
                put("backup_id", backup.id)
                put("recovered_grn", recoveredGrn)
                // 다른 소유자 앞으로 되살렸으면 원래 소유자와 함께 남긴다
                if (owner != deleted.owner) {
                    put("original_owner", deleted.owner.id)
                    put("owner", owner.id)
                }
            }
        auditRecorder.record(actor, AuditEventType.DATABASE_DELETED_RECOVER, GrnParser.format(deleted.owner.id, deleted.id), details)
        return OperationAcceptedResponse.of(operation, DatabaseOperationResource(recoveredGrn, recovered.status.name.lowercase()))
    }

    /**
     * 되살리는 DB면 공유 DB 서버에 만든 database에 백업을 넣는다. 아니면 아무것도 하지 않는다.
     * 발급 작업에서 database·계정을 만든 뒤 부른다. 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
     */
    fun fillFromBackup(database: Database) {
        val source = database.recoveredFrom ?: return
        val backupService = checkNotNull(backupServiceProvider.ifAvailable) { "백업 기능이 설정되지 않았습니다." }
        // 요청 뒤 보관 기간이 지나 백업이 정리됐으면 로더가 404를 내고, 발급 실패로 끝난다
        val backup = subResourceLoader.load(SystemActor, source, Action.ADMIN_RECOVER_DATABASE, deletedReader, backupReader).child
        backupService.restore(backup, database.id)
    }

    private fun resolveOwner(
        actor: Actor,
        original: Owner,
        targetTeam: Team?,
        targetUserId: String?,
    ): Owner {
        val requested = targetTeam?.let { Owner.Team(it.id) } ?: targetUserId?.let { Owner.User(it) }
        val originalExists = exists(actor, original)
        if (requested == null || requested == original) {
            if (!originalExists) throw invalidOwner("원래 소유자가 없어(탈퇴·해체) 되살린 DB를 받을 소유자를 보내야 합니다.")
            return original
        }
        if (originalExists) throw invalidOwner("원래 소유자가 있으면 다른 소유자 앞으로 되살릴 수 없습니다.")
        // 팀 앞으로 DB를 만드는 다른 동작과 같이 승인된 팀만 받는다
        if (targetTeam != null && !targetTeam.approved) throw BusinessException(ErrorCode.TEAM_NOT_APPROVED)
        if (targetUserId != null && !exists(actor, requested)) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        return requested
    }

    /**
     * 사용 기간은 되살린 DB의 소유자 기준이다 (개인 14일, 팀 31일, 소유자가 관리자인 개인 DB는 31일).
     * 요청자는 언제나 관리자라 발급(7.2)처럼 요청자 역할로 정하면 일반 사용자의 DB도 31일이 된다
     */
    private fun lifetimeOf(owner: Owner): Duration =
        when (owner) {
            is Owner.Team -> {
                DatabaseProvisionService.TEAM_LIFETIME
            }

            is Owner.User -> {
                if (userService.findById(owner.id)?.role == Role.ADMIN) {
                    DatabaseProvisionService.TEAM_LIFETIME
                } else {
                    DatabaseProvisionService.PERSONAL_LIFETIME
                }
            }
        }

    // 탈퇴한 사용자, 해체 중이거나 해체된 팀은 없는 소유자로 본다
    private fun exists(
        actor: Actor,
        owner: Owner,
    ): Boolean =
        when (owner) {
            is Owner.User -> {
                userService.findById(owner.id)?.let { it.deletedAt == null } ?: false
            }

            is Owner.Team -> {
                try {
                    teamLoader.load(actor, owner.id, Action.ADMIN_RECOVER_DATABASE, teamService).status !in GONE_TEAM
                } catch (e: BusinessException) {
                    if (e.errorCode != ErrorCode.RESOURCE_NOT_FOUND) throw e
                    false
                }
            }
        }

    private fun invalidOwner(message: String) =
        BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail("owner", message))))

    private fun retention(): Duration = Duration.ofDays(backupProperties.retentionDays.toLong())

    private companion object {
        val GONE_TEAM = setOf(TeamStatus.DISSOLVING, TeamStatus.DISSOLVED)
    }
}
