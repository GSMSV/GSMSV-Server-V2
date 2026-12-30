package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.AppSummaryResponse
import com.gsmsv.api.app.dto.CreateAppRequest
import com.gsmsv.api.app.dto.CreateAppResponse
import com.gsmsv.api.app.dto.UpdateAppRequest
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.service.AppCommandService
import com.gsmsv.api.app.service.AppQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Authenticated
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.team.service.TeamService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
class AppController(
    private val appCommandService: AppCommandService,
    private val teamLoader: TeamLoader,
    private val teamService: TeamService,
    private val appQueryService: AppQueryService,
    private val serviceResourceLoader: ServiceResourceLoader,
    private val appResourceReader: AppResourceReader,
) {
    /** `owner`는 `me` 또는 `team-…`이다. 볼 수 없는 팀이면 빈 목록이 아니라 404다 */
    @Authenticated
    @GetMapping("/api/v2/apps")
    fun listApps(
        @CurrentUser user: AuthenticatedUser,
        @RequestParam(required = false) owner: String?,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<AppSummaryResponse> = appQueryService.list(user.toActor(), parseOwner(user, owner), page)

    @RequirePermission(Action.VIEW)
    @GetMapping("/api/v2/apps/{app_grn}")
    fun getApp(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
    ): CreateAppResponse {
        val actor = user.toActor()
        val app = serviceResourceLoader.load(actor, grn.value, Action.VIEW, appResourceReader)
        return appQueryService.get(actor, app)
    }

    @RequirePermission(Action.UPDATE)
    @PatchMapping("/api/v2/apps/{app_grn}")
    fun updateApp(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @Valid @RequestBody request: UpdateAppRequest,
    ): CreateAppResponse {
        val actor = user.toActor()
        return appCommandService.rename(actor, grn.value, request.name)
    }

    @RequirePermission(Action.EXTEND)
    @PostMapping("/api/v2/apps/{app_grn}/extend")
    fun extendApp(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
    ): CreateAppResponse = appCommandService.extend(user.toActor(), grn.value)

    @RequirePermission(Action.DELETE)
    @Idempotent
    @DeleteMapping("/api/v2/apps/{app_grn}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun deleteApp(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @RequestHeader(ConfirmationHeaders.NAME_HEADER, required = false) confirmName: String?,
    ): OperationAcceptedResponse<CreateAppResponse> {
        val actor = user.toActor()
        return appCommandService.beginDeletion(actor, grn.value, user.userId, confirmName)
    }

    @Authenticated
    @Idempotent
    @PostMapping("/api/v2/apps")
    @ResponseStatus(HttpStatus.CREATED)
    fun createPersonalApp(
        @CurrentUser user: AuthenticatedUser,
        @Valid @RequestBody request: CreateAppRequest,
    ): CreateAppResponse = appCommandService.createPersonalApp(user, request.name)

    @RequirePermission(Action.CREATE)
    @Idempotent
    @PostMapping("/api/v2/teams/{team_id}/apps")
    @ResponseStatus(HttpStatus.CREATED)
    fun createTeamApp(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @Valid @RequestBody request: CreateAppRequest,
    ): CreateAppResponse {
        val team = teamLoader.load(user.toActor(), teamId, Action.CREATE, teamService)
        return appCommandService.createTeamApp(user, team, request.name)
    }

    private fun parseOwner(
        user: AuthenticatedUser,
        owner: String?,
    ): Owner? =
        when (owner) {
            null -> null
            "me" -> Owner.User(user.userId)
            else -> Owner.Team(IdParser.requireTeamId(owner))
        }
}
