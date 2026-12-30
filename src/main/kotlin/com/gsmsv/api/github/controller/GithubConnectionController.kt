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
import com.gsmsv.api.global.authorization.Authenticated
import com.gsmsv.api.global.authorization.GithubConnectionLoader
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.Public
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import jakarta.validation.Valid
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** GitHub 앱 설치 연결 개인 경로 (Contracts-V2 `openapi/github.yaml`). */
@RestController
class GithubConnectionController(
    private val queryService: GithubConnectionQueryService,
    private val commandService: GithubConnectionCommandService,
    private val connectionLoader: GithubConnectionLoader,
    private val connectionReader: GithubConnectionResourceReader,
) {
    @Authenticated
    @GetMapping("/api/v2/github/connections")
    fun listPersonal(
        @CurrentUser user: AuthenticatedUser,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<GithubConnectionSummaryResponse> = queryService.list(Owner.User(user.userId), page)

    @Authenticated
    @Idempotent
    @PostMapping("/api/v2/github/connections")
    @ResponseStatus(HttpStatus.CREATED)
    fun startPersonal(
        @CurrentUser user: AuthenticatedUser,
        @Valid @RequestBody(required = false) request: StartGithubConnectionRequest?,
    ): GithubConnectionStartResponse = commandService.start(user.toActor(), Owner.User(user.userId), request?.redirect)

    @RequirePermission(Action.DISCONNECT_GITHUB_CONNECTION)
    @DeleteMapping("/api/v2/github/connections/{connection_id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun disconnectPersonal(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("connection_id") connectionId: String,
    ) {
        val connection = loadPersonal(user, connectionId, Action.DISCONNECT_GITHUB_CONNECTION)
        commandService.disconnect(connection)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @Idempotent
    @PostMapping("/api/v2/github/connections/{connection_id}/reconnect")
    fun reconnectPersonal(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("connection_id") connectionId: String,
        @Valid @RequestBody(required = false) request: StartGithubConnectionRequest?,
    ): GithubConnectionStartResponse {
        val connection = loadPersonal(user, connectionId, Action.MANAGE_GITHUB_CONNECTION)
        return commandService.reconnect(connection, request?.redirect)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @GetMapping("/api/v2/github/connections/{connection_id}/repositories")
    fun listPersonalRepositories(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("connection_id") connectionId: String,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<GithubRepositoryResponse> {
        val connection = loadPersonal(user, connectionId, Action.MANAGE_GITHUB_CONNECTION)
        return queryService.listRepositories(connection, page)
    }

    @RequirePermission(Action.MANAGE_GITHUB_CONNECTION)
    @GetMapping("/api/v2/github/connections/{connection_id}/branches")
    fun listPersonalBranches(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("connection_id") connectionId: String,
        @RequestParam repo: String,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<GithubBranchResponse> {
        val connection = loadPersonal(user, connectionId, Action.MANAGE_GITHUB_CONNECTION)
        return queryService.listBranches(connection, repo, page)
    }

    @Public
    @GetMapping("/api/v2/github/callback")
    fun callback(
        @RequestParam(required = false) code: String?,
        @RequestParam(name = "installation_id", required = false) installationId: String?,
        @RequestParam(name = "setup_action", required = false) setupAction: String?,
        @RequestParam(required = false) state: String?,
    ): ResponseEntity<Void> =
        ResponseEntity
            .status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, commandService.handleCallback(code, installationId, setupAction, state))
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .build()

    private fun loadPersonal(
        user: AuthenticatedUser,
        connectionId: String,
        action: Action,
    ): GithubConnection = connectionLoader.load(user.toActor(), connectionId, action, connectionReader)
}
