package com.gsmsv.api.vm.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Authenticated
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.vm.dto.CreateVmRequest
import com.gsmsv.api.vm.dto.CreatedVmResource
import com.gsmsv.api.vm.service.VmCommandService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** VM 만들기 (Contracts-V2 `openapi/vm.yaml` 4.3·4.4). 끝나기 전에도 항상 `202`로 답한다 */
@RestController
class VmCreateController(
    private val vmCommandService: VmCommandService,
    private val teamLoader: TeamLoader,
    private val teamService: TeamService,
) {
    /** 4.3 개인 VM 만들기. 본인 앞으로만 만들므로 로더가 없다 */
    @Authenticated
    @Idempotent
    @PostMapping("/api/v2/vms")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun createPersonalVm(
        @CurrentUser user: AuthenticatedUser,
        @Valid @RequestBody request: CreateVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> = vmCommandService.createPersonalVm(user, request)

    /** 4.4 팀 VM 만들기. 팀장·DevOps·관리자. 승인되지 않은 팀은 로더가 403 `TEAM_NOT_APPROVED`로 막는다 */
    @RequirePermission(Action.CREATE)
    @Idempotent
    @PostMapping("/api/v2/teams/{team_id}/vms")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun createTeamVm(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("team_id") teamId: String,
        @Valid @RequestBody request: CreateVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val team = teamLoader.load(user.toActor(), teamId, Action.CREATE, teamService)
        return vmCommandService.createTeamVm(user, team, request)
    }
}
