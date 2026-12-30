package com.gsmsv.api.github.controller

import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.dto.GithubBranchResponse
import com.gsmsv.api.github.dto.GithubConnectionStartResponse
import com.gsmsv.api.github.dto.GithubConnectionSummaryResponse
import com.gsmsv.api.github.dto.GithubRepositoryResponse
import com.gsmsv.api.github.dto.StartGithubConnectionRequest
import com.gsmsv.api.github.repository.GithubConnectionResourceReader
import com.gsmsv.api.github.service.GithubConnectionCommandService
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.GithubConnectionLoader
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.team.service.TeamService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** GitHub 앱 설치 연결 팀 경로 (Contracts-V2 `openapi/github.yaml`). [GithubConnectionController]의 팀 버전이다. */
@RestController
class GithubTeamConnectionController(
    private val queryService: GithubConnectionQueryService,
    private val commandService: GithubConnectionCommandService,
    private val connectionLoader: GithubConnectionLoader,
    private val connectionReader: GithubConnectionResourceReader,
    private val teamLoader: TeamLoader,
    private val teamService: TeamService,
) {
    @RequirePermission(Action.VIEW)
    @GetMapping("/api/v2/teams/{team_id}/github/connections")
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<GithubConnectionSummaryResponse> {
        val team = teamLoader.load(user.toActor(), teamId, Action.VIEW, teamService)
        return queryService.list(Owner.Team(team.id), page)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @Idempotent
    @PostMapping("/api/v2/teams/{team_id}/github/connections")
    @ResponseStatus(HttpStatus.CREATED)
    fun start(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @Valid @RequestBody(required = false) request: StartGithubConnectionRequest?,
    ): GithubConnectionStartResponse {
        val actor = user.toActor()
        val team = teamLoader.load(actor, teamId, Action.MANAGE_GITHUB_CONNECTION, teamService)
        return commandService.start(actor, Owner.Team(team.id), request?.redirect)
    }

    @RequirePermission(Action.DISCONNECT_GITHUB_CONNECTION)
    @DeleteMapping("/api/v2/teams/{team_id}/github/connections/{connection_id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun disconnect(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @PathVariable("connection_id") connectionId: String,
    ) {
        val connection = loadTeamScoped(user, teamId, connectionId, Action.DISCONNECT_GITHUB_CONNECTION)
        commandService.disconnect(connection)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @Idempotent
    @PostMapping("/api/v2/teams/{team_id}/github/connections/{connection_id}/reconnect")
    fun reconnect(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @PathVariable("connection_id") connectionId: String,
        @Valid @RequestBody(required = false) request: StartGithubConnectionRequest?,
    ): GithubConnectionStartResponse {
        val connection = loadTeamScoped(user, teamId, connectionId, Action.MANAGE_GITHUB_CONNECTION)
        return commandService.reconnect(connection, request?.redirect)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @GetMapping("/api/v2/teams/{team_id}/github/connections/{connection_id}/repositories")
    fun listRepositories(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @PathVariable("connection_id") connectionId: String,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<GithubRepositoryResponse> {
        val connection = loadTeamScoped(user, teamId, connectionId, Action.MANAGE_GITHUB_CONNECTION)
        return queryService.listRepositories(connection, page)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @GetMapping("/api/v2/teams/{team_id}/github/connections/{connection_id}/branches")
    fun listBranches(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @PathVariable("connection_id") connectionId: String,
        @RequestParam repo: String,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<GithubBranchResponse> {
        val connection = loadTeamScoped(user, teamId, connectionId, Action.MANAGE_GITHUB_CONNECTION)
        return queryService.listBranches(connection, repo, page)
    }

    /** 연결을 불러온 뒤 실제 소유 팀이 경로의 팀과 같은지 확인한다. 다르면 404(다른 팀의 연결 id) */
    private fun loadTeamScoped(
        user: AuthenticatedUser,
        teamId: String,
        connectionId: String,
        action: Action,
    ): GithubConnection {
        val connection = connectionLoader.load(user.toActor(), connectionId, action, connectionReader)
        if (connection.owner != Owner.Team(teamId)) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        return connection
    }
}
