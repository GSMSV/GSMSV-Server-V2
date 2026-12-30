package com.gsmsv.api.team.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.team.dto.TeamDissolutionAcceptedResponse
import com.gsmsv.api.team.service.TeamDissolutionService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/admin/teams")
class AdminTeamDissolutionController(
    private val dissolutionService: TeamDissolutionService,
) {
    @RequirePermission(Action.APPROVE_DISBAND_TEAM)
    @PostMapping("/{team_id}/dissolution/approve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun approve(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
    ): TeamDissolutionAcceptedResponse = dissolutionService.approve(user.toActor(), teamId)
}
