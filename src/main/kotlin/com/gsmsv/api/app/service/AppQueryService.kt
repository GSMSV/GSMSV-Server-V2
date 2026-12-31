package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.dto.AppEnvironmentResponse
import com.gsmsv.api.app.dto.AppSummaryResponse
import com.gsmsv.api.app.dto.CreateAppResponse
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.response.CreatedByResponse
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.response.OwnerResponse
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.service.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AppQueryService(
    private val loader: ServiceResourceLoader,
    private val reader: AppResourceReader,
    private val permissionsResolver: PermissionsResolver,
    private val userService: UserService,
    private val teamService: TeamService,
    private val environmentRepository: AppEnvironmentRepository,
) {
    /** [owner]가 null이면 볼 수 있는 앱 전부, 볼 수 없는 소유자면 404다 */
    @Transactional(readOnly = true)
    fun list(
        actor: Actor,
        owner: Owner?,
        page: CursorPageRequest,
    ): CursorPage<AppSummaryResponse> {
        val cursor = page.decodedCursor()
        val rows =
            loader
                .listVisible(actor, reader, owner)
                .sortedWith(compareByDescending<App> { it.createdAt }.thenByDescending { it.id })
                .filter { cursor == null || it.createdAt < cursor.createdAt || (it.createdAt == cursor.createdAt && it.id < cursor.id) }
                .take(page.limit + 1)
        val ownerNames = ownerNamesOf(rows.take(page.limit).map { it.owner })
        val creatorNames = userService.findActiveNamesByIds(rows.take(page.limit).map { it.createdByUserId }.toSet())
        return CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }) {
            toSummary(actor, it, ownerNames[it.owner].orEmpty(), creatorNames[it.createdByUserId])
        }
    }

    @Transactional(readOnly = true)
    fun get(
        actor: Actor,
        app: App,
    ): CreateAppResponse {
        val owner = app.owner
        val users = userService.findSummariesByIds(listOfNotNull(owner.id.takeIf { owner is Owner.User }))
        val creatorName = userService.findActiveNamesByIds(listOf(app.createdByUserId))[app.createdByUserId]
        val ownerName =
            when (owner) {
                is Owner.User -> users[owner.id]?.name.orEmpty()
                is Owner.Team -> teamService.findById(owner.id)?.name.orEmpty()
            }
        return CreateAppResponse(
            grn = GrnParser.format(owner.id, app.id),
            id = app.id,
            name = app.name,
            owner = OwnerResponse.of(owner, ownerName),
            status = app.status,
            createdBy = CreatedByResponse.of(creatorName),
            createdAt = app.createdAt,
            updatedAt = app.updatedAt,
            expiresAt = app.expiresAt,
            permissions = permissionsResolver.resolve(actor, app, APP_ACTIONS),
            envs = environmentRepository.findAllByAppId(app.id).map { AppEnvironmentResponse(it.id, it.name) },
        )
    }

    private fun toSummary(
        actor: Actor,
        app: App,
        ownerName: String,
        creatorName: String?,
    ) = AppSummaryResponse(
        grn = GrnParser.format(app.owner.id, app.id),
        id = app.id,
        name = app.name,
        owner = OwnerResponse.of(app.owner, ownerName),
        status = app.status,
        createdBy = CreatedByResponse.of(creatorName),
        createdAt = app.createdAt,
        updatedAt = app.updatedAt,
        expiresAt = app.expiresAt,
        permissions = permissionsResolver.resolve(actor, app, APP_ACTIONS),
    )

    /** 한 페이지의 소유자 이름을 한 번에 읽는다. 사용자는 한 번에, 팀은 서로 다른 팀마다 한 번 읽는다 */
    private fun ownerNamesOf(owners: List<Owner>): Map<Owner, String> {
        val distinct = owners.toSet()
        val users = userService.findSummariesByIds(distinct.filterIsInstance<Owner.User>().map { it.id })
        return distinct.associateWith { owner ->
            when (owner) {
                is Owner.User -> users[owner.id]?.name.orEmpty()
                is Owner.Team -> teamService.findById(owner.id)?.name.orEmpty()
            }
        }
    }

    private companion object {
        val APP_ACTIONS = listOf(Action.VIEW, Action.UPDATE, Action.EXTEND, Action.DELETE)
    }
}
