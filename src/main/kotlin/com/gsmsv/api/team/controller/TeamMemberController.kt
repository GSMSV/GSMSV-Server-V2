package com.gsmsv.api.team.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.team.dto.ChangeMemberRoleRequest
import com.gsmsv.api.team.dto.ChangeMemberRoleResponse
import com.gsmsv.api.team.dto.TransferLeaderRequest
import com.gsmsv.api.team.dto.TransferLeaderResponse
import com.gsmsv.api.team.service.TeamMemberService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/teams/{team_id}")
class TeamMemberController(
    private val teamMemberService: TeamMemberService,
) {
    @RequirePermission(Action.REMOVE_MEMBER)
    @DeleteMapping("/members/{member_id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeMember(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @PathVariable("member_id") memberId: String,
    ) = teamMemberService.removeMember(user.toActor(), teamId, memberId)

    @RequirePermission(Action.LEAVE_TEAM)
    @PostMapping("/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun leaveTeam(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
    ) = teamMemberService.leaveTeam(user.toActor(), teamId)

    @RequirePermission(Action.REVOKE_DEVOPS)
    @PutMapping("/members/{member_id}/role")
    fun changeMemberRole(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @PathVariable("member_id") memberId: String,
        @Valid @RequestBody request: ChangeMemberRoleRequest,
    ): ChangeMemberRoleResponse = teamMemberService.changeRole(user.toActor(), teamId, memberId, request.role)

    @RequirePermission(Action.TRANSFER_LEADER)
    @PostMapping("/leader-transfer")
    fun transferLeader(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @Valid @RequestBody request: TransferLeaderRequest,
    ): TransferLeaderResponse = teamMemberService.transferLeader(user.toActor(), teamId, request.memberId)
}
