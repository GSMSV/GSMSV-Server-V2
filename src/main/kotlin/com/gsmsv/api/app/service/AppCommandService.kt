package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.dto.CreateAppResponse
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppQuotaLock
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.ServiceResourceReader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.user.service.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

@Service
class AppCommandService(
    private val appRepository: AppRepository,
    private val quotaLock: AppQuotaLock,
    private val userService: UserService,
    private val permissionsResolver: PermissionsResolver,
    private val environmentRepository: AppEnvironmentRepository,
    private val operationService: OperationService,
    private val appQueryService: AppQueryService,
    private val resourceLoader: ServiceResourceLoader,
    private val resourceReader: AppResourceReader,
) {
    private val lockingReader =
        object : ServiceResourceReader<App> by resourceReader {
            override fun findById(id: String): App? = appRepository.findForUpdate(id)
        }

    @Transactional
    fun rename(
        actor: Actor,
        grn: String,
        name: String,
    ): CreateAppResponse {
        val app = resourceLoader.load(actor, grn, Action.UPDATE, lockingReader)
        val normalizedName = name.trim()
        if (normalizedName.codePointCount(0, normalizedName.length) !in 1..30) {
            throw BusinessException(ErrorCode.VALIDATION_FAILED)
        }
        if (app.status == "deleting") throw BusinessException(ErrorCode.CONFLICT)
        app.rename(normalizedName)
        return appQueryService.get(actor, appRepository.saveAndFlush(app))
    }

    @Transactional
    fun beginDeletion(
        actor: Actor,
        grn: String,
        createdBy: String,
        confirmName: String?,
    ): OperationAcceptedResponse<CreateAppResponse> {
        val app = resourceLoader.load(actor, grn, Action.DELETE, lockingReader)
        ConfirmationHeaders.requireName(confirmName, app.name)
        // 지난 삭제가 실패로 끝나 deleting에 남은 앱만 다시 지운다. 행을 잠그고 읽었으므로 동시 요청은 여기서 409가 된다 (#231)
        if (app.status == "deleting" && operationService.hasUnfinished(app, setOf(OperationType.APP_DELETE))) {
            throw BusinessException(ErrorCode.CONFLICT)
        }
        app.beginDeletion()
        val saved = appRepository.saveAndFlush(app)
        val operation = operationService.register(OperationType.APP_DELETE, saved, createdBy)
        return OperationAcceptedResponse.of(operation, appQueryService.get(actor, saved))
    }

    @Transactional
    fun finishDeletion(app: App) {
        environmentRepository.deleteAllByAppId(app.id)
        appRepository.delete(app)
    }

    @Transactional
    fun createPersonalApp(
        user: AuthenticatedUser,
        name: String,
    ): CreateAppResponse {
        val owner = Owner.User(user.userId)
        val expiresAfter = if (user.role == Role.ADMIN) TEAM_LIFETIME else PERSONAL_LIFETIME
        return create(user, owner, name, AppQuota.PERSONAL_COUNT, expiresAfter)
    }

    @Transactional
    fun createTeamApp(
        user: AuthenticatedUser,
        team: Team,
        name: String,
    ): CreateAppResponse = create(user, Owner.Team(team.id), name, AppQuota.TEAM_COUNT, TEAM_LIFETIME, team.name)

    private fun create(
        user: AuthenticatedUser,
        owner: Owner,
        name: String,
        limit: Long,
        lifetime: Duration,
        teamName: String? = null,
    ): CreateAppResponse {
        val normalizedName = name.trim()
        if (normalizedName.codePointCount(0, normalizedName.length) !in 1..30) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("name", "앱 이름은 공백 제거 후 1~30자여야 합니다."))),
            )
        }
        val ownerType = if (owner is Owner.User) AppOwnerType.USER else AppOwnerType.TEAM
        quotaLock.lock(ownerType, owner.id)
        if (appRepository.countByOwnerTypeAndOwnerId(ownerType, owner.id) >= limit) {
            throw BusinessException(ErrorCode.APP_QUOTA_EXCEEDED)
        }
        val creatorName = userService.findSummariesByIds(listOf(user.userId)).getValue(user.userId).name
        val app =
            appRepository.save(
                App(IdGenerator.resourceId(ResourceType.APP), normalizedName, owner, user.userId, Instant.now().plus(lifetime)),
            )
        val permissions = permissionsResolver.resolve(user.toActor(), app, APP_ACTIONS)
        return CreateAppResponse.from(app, teamName ?: creatorName, creatorName, permissions)
    }

    companion object {
        private val PERSONAL_LIFETIME = Duration.ofDays(14)
        private val TEAM_LIFETIME = Duration.ofDays(31)
        private val APP_ACTIONS = listOf(Action.VIEW, Action.UPDATE, Action.EXTEND, Action.DELETE)
    }
}
