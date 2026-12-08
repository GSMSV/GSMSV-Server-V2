package com.gsmsv.api.database.service

import com.gsmsv.api.database.config.DatabaseProperties
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.dto.CreateDatabaseRequest
import com.gsmsv.api.database.dto.DatabaseOperationResource
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 개인 DB(7.2)와 팀 DB(7.3) 발급. 권한 판단은 끝난 상태로 부른다 (개인은 본인, 팀은 `TeamLoader`가 돌려준 [Team]).
 *
 * 요청 안에서는 한도·쓰기 금지를 검사하고 `creating` DB와 operation을 저장해 202로 답한다.
 * 공유 DB 서버에 실제로 만드는 일은 [DatabaseProvisionPoller]가 끝나지 않은 `db.create` operation을 찾아 이어서 한다.
 *
 * 첫 사용 기간은 계약 `services/database.md`의 "VM 사용 기간 규칙을 그대로 따른다"에 따라 개인 14일, 팀 31일, 관리자 개인 DB는 팀과 같은 31일이다 (#223).
 */
@Service
class DatabaseProvisionService(
    private val databaseRepository: DatabaseRepository,
    private val advisoryLock: AdvisoryLock,
    private val usageReader: DatabaseUsageReader,
    private val operationService: OperationService,
    private val properties: DatabaseProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Transactional
    fun createPersonal(
        user: AuthenticatedUser,
        request: CreateDatabaseRequest,
    ): OperationAcceptedResponse<DatabaseOperationResource> {
        val lifetime = if (user.role == Role.ADMIN) TEAM_LIFETIME else PERSONAL_LIFETIME
        return create(user, Owner.User(user.userId), request, properties.countLimit.personal, lifetime)
    }

    @Transactional
    fun createTeam(
        user: AuthenticatedUser,
        team: Team,
        request: CreateDatabaseRequest,
    ): OperationAcceptedResponse<DatabaseOperationResource> =
        create(user, Owner.Team(team.id), request, properties.countLimit.team, TEAM_LIFETIME)

    private fun create(
        user: AuthenticatedUser,
        owner: Owner,
        request: CreateDatabaseRequest,
        countLimit: Int,
        lifetime: Duration,
    ): OperationAcceptedResponse<DatabaseOperationResource> {
        // 엔진은 요청 검증(Bean Validation)이 끝냈다. 이름은 이름 수정(7.7)과 같은 규칙으로 여기서 본다
        val name = request.name.trim()
        if (!Database.isValidName(name)) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("name", Database.NAME_RULE_MESSAGE))),
            )
        }
        val engine = DatabaseEngine.MYSQL
        val ownerType = if (owner is Owner.User) Database.OwnerType.USER else Database.OwnerType.TEAM

        advisoryLock.lock("database:quota:${ownerType.name}:${owner.id}")
        // 쓰기 금지는 소유자 단위다. 사용량 조회(DatabaseQuotaService)와 같은 기준으로 공유 DB 용량을 넘었는지 본다
        val storageLimitGib = if (owner is Owner.User) properties.storageLimit.personalGib else properties.storageLimit.teamGib
        if (usageReader.ownerUsedGib(owner) > storageLimitGib) {
            throw BusinessException(ErrorCode.WRITE_LOCKED_OWNER)
        }
        val used = databaseRepository.countByOwnerTypeAndOwnerIdAndStatusNotAndDeletedAtIsNull(ownerType, owner.id, DatabaseStatus.FAILED)
        if (used >= countLimit) {
            throw BusinessException(ErrorCode.QUOTA_EXCEEDED, details = mapOf("limit" to countLimit, "used" to used))
        }

        val id = IdGenerator.resourceId(ResourceType.DATABASE)
        val database = databaseRepository.save(Database.create(id, name, owner, engine, user.userId, Instant.now(clock).plus(lifetime)))
        val operation = operationService.register(OperationType.DATABASE_CREATE, database, user.userId)
        return OperationAcceptedResponse.of(
            operation,
            DatabaseOperationResource(GrnParser.format(owner.id, database.id), database.status.name.lowercase()),
        )
    }

    companion object {
        internal val PERSONAL_LIFETIME: Duration = Duration.ofDays(14)
        internal val TEAM_LIFETIME: Duration = Duration.ofDays(31)
    }
}
