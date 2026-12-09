package com.gsmsv.api.monitoring.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.PlatformLoader
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.monitoring.dto.InfraNodeListResponse
import com.gsmsv.api.monitoring.dto.NodeVmListResponse
import com.gsmsv.api.monitoring.service.AdminInfraService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/admin/infra/nodes")
class AdminInfraController(
    private val platformLoader: PlatformLoader,
    private val adminInfraService: AdminInfraService,
) {
    /** 노드 자원 현황 (11.13). 관리자가 아니면 403 `ACCESS_DENIED` */
    @RequirePermission(Action.VIEW_INFRA)
    @GetMapping
    fun listNodes(
        @CurrentUser user: AuthenticatedUser,
    ): InfraNodeListResponse {
        platformLoader.authorize(user.toActor(), Action.VIEW_INFRA)
        return InfraNodeListResponse(adminInfraService.listNodes())
    }

    /** 노드별 VM 목록 (11.15). 없는 노드는 404 `RESOURCE_NOT_FOUND`, 노드가 응답하지 않으면 503 `UPSTREAM_UNAVAILABLE` */
    @RequirePermission(Action.VIEW_INFRA)
    @GetMapping("/{node}/vms")
    fun listNodeVms(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable node: String,
    ): NodeVmListResponse {
        val actor = user.toActor()
        platformLoader.authorize(actor, Action.VIEW_INFRA)
        return NodeVmListResponse(adminInfraService.listNodeVms(actor, node))
    }
}
