package com.gsmsv.api.team.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.team.dto.AdminTeamStatusResponse
import com.gsmsv.api.team.dto.AdminTeamSummaryResponse
import com.gsmsv.api.team.dto.RejectTeamRequest
import com.gsmsv.api.team.dto.RejectedTeamResponse
import com.gsmsv.api.team.service.AdminTeamService
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/admin/teams")
class AdminTeamController(
    private val adminTeamService: AdminTeamService,
) {
    @RequirePermission(Action.ADMIN_TEAM_READ)
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @RequestParam(required = false) status: String?,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<AdminTeamSummaryResponse> = adminTeamService.list(user.toActor(), status, page)

    @RequirePermission(Action.ADMIN_TEAM_APPROVE)
    @PostMapping("/{teamId}/approve")
    fun approve(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable teamId: String,
    ): AdminTeamStatusResponse = adminTeamService.approve(user.toActor(), teamId)

    @RequirePermission(Action.ADMIN_TEAM_REJECT)
    @PostMapping("/{teamId}/reject")
    fun reject(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable teamId: String,
        @Valid @RequestBody request: RejectTeamRequest,
    ): RejectedTeamResponse = adminTeamService.reject(user.toActor(), teamId, request.reason)
}
