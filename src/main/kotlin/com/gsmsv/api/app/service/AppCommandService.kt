package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.dto.CreateAppResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppQuotaLock
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.database.service.LinkedDatabaseExtender
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.ServiceResourceReader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.lifecycle.LifecycleStatus
import com.gsmsv.api.global.lifecycle.ResourceLifetime
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationResource
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.user.service.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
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
    private val cellRepository: AppCellRepository,
    private val linkedDatabaseExtender: LinkedDatabaseExtender,
    private val notificationSender: NotificationSender,
    private val clock: Clock = Clock.systemUTC(),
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
        if (app.lifecycleStatus == LifecycleStatus.DELETING) throw BusinessException(ErrorCode.CONFLICT)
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
        val (saved, operation) = startDeletion(app, createdBy)
        return OperationAcceptedResponse.of(operation, appQueryService.get(actor, saved))
    }

    /**
     * 만료 유예가 끝난 앱을 지운다 (Contracts-V2 원터치 배포 9장). 사용자 삭제와 같은 `app.delete` 작업이고 확인 헤더만 보지 않는다.
     * [app]은 `SYSTEM`이 `Action.EXPIRE_DELETE`로 잠가 읽은 값이다 ([lockingLoad])
     */
    @Transactional
    fun beginExpiryDeletion(app: App) {
        startDeletion(app, SYSTEM_OPERATION_CREATOR)
    }

    private fun startDeletion(
        app: App,
        createdBy: String,
    ): Pair<App, Operation> {
        // 지난 삭제가 실패로 끝나 deleting에 남은 앱만 다시 지운다. 행을 잠그고 읽었으므로 동시 요청은 여기서 409가 된다 (#231)
        if (app.lifecycleStatus == LifecycleStatus.DELETING && operationService.hasUnfinished(app, setOf(OperationType.APP_DELETE))) {
            throw BusinessException(ErrorCode.CONFLICT)
        }
        app.beginDeletion()
        val saved = appRepository.saveAndFlush(app)
        return saved to operationService.register(OperationType.APP_DELETE, saved, createdBy)
    }

    /**
     * 만료 7일 전부터 14일씩 늘린다 (8.7, [ResourceLifetime]). 정지(유예) 중이면 사용 중으로 돌아간다.
     * 칸에 연결한 DB의 만료 시각이 더 이르면 앱 만료 시각에 맞춰 함께 연장한다 (원터치 배포 9장).
     *
     * 앱을 멈추는 Infra 연동이 아직 없어 정지를 풀 때 다시 켤 서비스가 없다. 연동이 생기면 여기서 되돌린다.
     *
     * @throws BusinessException 삭제 중이면 409 `CONFLICT`, 아직 시기가 아니면 409 `EXTENSION_NOT_YET_AVAILABLE`
     */
    @Transactional
    fun extend(
        actor: Actor,
        grn: String,
    ): CreateAppResponse {
        val app = resourceLoader.load(actor, grn, Action.EXTEND, lockingReader)
        if (app.lifecycleStatus == LifecycleStatus.DELETING) throw BusinessException(ErrorCode.CONFLICT)
        app.extend(ResourceLifetime.extendedExpiry(clock.instant(), app.expiresAt))
        val saved = appRepository.saveAndFlush(app)
        // 연결한 DB는 앱과 같은 소유자다 (칸 설정 수정에서 확인한다). DB 쪽 로더가 다시 확인한다
        val databaseGrns = cellRepository.findDatabaseIdsByAppId(saved.id).map { GrnParser.format(saved.owner.id, it) }
        linkedDatabaseExtender.extendUntil(actor, databaseGrns, saved.expiresAt)
        return appQueryService.get(actor, saved)
    }

    /** 만료 처리처럼 같은 앱을 바꾸는 요청과 겹치면 안 되는 내부 작업이 행을 잠가 읽는다 */
    fun lockingLoad(
        actor: Actor,
        grn: String,
        action: Action,
    ): App = resourceLoader.load(actor, grn, action, lockingReader)

    @Transactional
    fun finishDeletion(app: App) {
        environmentRepository.deleteAllByAppId(app.id)
        appRepository.delete(app)
        val grn = GrnParser.format(app.owner.id, app.id)
        notificationSender.send(
            app.owner,
            NotificationMessage(NotificationCategory.DELETED, "앱을 삭제했습니다", "${app.name} 앱을 삭제했습니다.", NotificationResource(grn, app.name)),
        )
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
        val used = appRepository.countByOwnerTypeAndOwnerId(ownerType, owner.id)
        if (used >= limit) {
            throw BusinessException(ErrorCode.QUOTA_EXCEEDED, details = mapOf("limit" to limit, "used" to used))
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
