package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.CellDetailResponse
import com.gsmsv.api.app.dto.UpdateCellRequest
import com.gsmsv.api.app.dto.UpdateCellResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppCellCommandService
import com.gsmsv.api.app.service.AppCellQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 8.15·8.16 칸(서비스 × 환경) 상세·설정 수정. 서비스 id는 로더로, 환경 id는 같은 앱 소속인지 쿼리 서비스가 확인한다 */
@RestController
@RequestMapping("/api/v2/apps/{app_grn}/services/{service_id}/envs/{env_id}")
class AppCellController(
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val queryService: AppCellQueryService,
    private val commandService: AppCellCommandService,
) {
    /** 8.15 칸 상세. 개인 본인 / 팀 팀원 전원 */
    @RequirePermission(Action.VIEW)
    @GetMapping
    fun get(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @PathVariable("env_id") environmentId: String,
    ): CellDetailResponse {
        val actor = user.toActor()
        val loaded = subResourceLoader.load(actor, grn.value, serviceId, Action.VIEW, appReader, serviceReader)
        return queryService.get(actor, loaded.parent, loaded.child, environmentId)
    }

    /** 8.16 칸 설정 수정. 개인 본인 / 팀 팀장·DevOps */
    @RequirePermission(Action.UPDATE)
    @PatchMapping
    fun update(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @PathVariable("env_id") environmentId: String,
        @Valid @RequestBody request: UpdateCellRequest,
    ): UpdateCellResponse {
        val actor = user.toActor()
        val loaded = subResourceLoader.load(actor, grn.value, serviceId, Action.UPDATE, appReader, serviceReader)
        return commandService.update(actor, loaded.parent, loaded.child, environmentId, request)
    }
}
