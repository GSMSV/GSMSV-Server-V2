package com.gsmsv.api.user.controller

import com.gsmsv.api.global.authorization.Authenticated
import com.gsmsv.api.global.authorization.Public
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.service.UserConnectionService
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/users/me/connections")
class UserConnectionController(
    private val service: UserConnectionService,
) {
    @Authenticated
    @GetMapping("/github/authorize")
    fun authorizeGitHub(
        @CurrentUser user: AuthenticatedUser,
    ): ResponseEntity<Void> = redirect(service.startAuthorization(user.userId, ConnectionProvider.GITHUB))

    @Public
    @GetMapping("/github/callback")
    fun githubCallback(
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) state: String?,
        @RequestParam(required = false) error: String?,
    ): ResponseEntity<Void> = redirect(service.handleCallback(ConnectionProvider.GITHUB, code, state, error))

    @Authenticated
    @DeleteMapping("/github")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun disconnectGitHub(
        @CurrentUser user: AuthenticatedUser,
    ) = service.disconnect(user.userId, ConnectionProvider.GITHUB)

    @Authenticated
    @GetMapping("/discord/authorize")
    fun authorizeDiscord(
        @CurrentUser user: AuthenticatedUser,
    ): ResponseEntity<Void> = redirect(service.startAuthorization(user.userId, ConnectionProvider.DISCORD))

    @Public
    @GetMapping("/discord/callback")
    fun discordCallback(
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) state: String?,
        @RequestParam(required = false) error: String?,
    ): ResponseEntity<Void> = redirect(service.handleCallback(ConnectionProvider.DISCORD, code, state, error))

    @Authenticated
    @DeleteMapping("/discord")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun disconnectDiscord(
        @CurrentUser user: AuthenticatedUser,
    ) = service.disconnect(user.userId, ConnectionProvider.DISCORD)

    private fun redirect(location: String): ResponseEntity<Void> =
        ResponseEntity
            .status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, location)
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .build()
}
