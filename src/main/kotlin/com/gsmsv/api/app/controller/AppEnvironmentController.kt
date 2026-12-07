package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.EnvironmentDetailResponse
import com.gsmsv.api.app.dto.EnvironmentSummaryResponse
import com.gsmsv.api.app.dto.UpdateEnvironmentRequest
import com.gsmsv.api.app.repository.AppEnvironmentResourceReader
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.service.AppEnvironmentCommandService
import com.gsmsv.api.app.service.AppEnvironmentQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/apps/{app_grn}/envs")
class AppEnvironmentController(
    private val loader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val environmentReader: AppEnvironmentResourceReader,
    private val queryService: AppEnvironmentQueryService,
    private val commandService: AppEnvironmentCommandService,
) {
    /** 8.42 환경 목록. 개인 본인·팀 팀원 전원이 본다 */
    @RequirePermission(Action.VIEW)
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<EnvironmentSummaryResponse> {
        val app = loader.load(user.toActor(), grn.value, Action.VIEW, appReader)
        return queryService.list(app, page)
    }

    /** 8.43 환경 상세. 실제 부모 앱이 요청의 앱과 다른 환경 id는 로더가 404를 낸다 */
    @RequirePermission(Action.VIEW)
    @GetMapping("/{env_id}")
    fun get(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("env_id") environmentId: String,
    ): EnvironmentDetailResponse {
        val actor = user.toActor()
        val loaded = subResourceLoader.load(actor, grn.value, environmentId, Action.VIEW, appReader, environmentReader)
        return queryService.get(actor, loaded.parent, loaded.child)
    }

    /** 8.13 환경 수정. 보낸 필드만 바꾼다. 개인 본인, 팀 팀장·DevOps */
    @RequirePermission(Action.UPDATE)
    @PatchMapping("/{env_id}")
    fun update(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("env_id") environmentId: String,
        @Valid @RequestBody request: UpdateEnvironmentRequest,
    ): EnvironmentDetailResponse = commandService.update(user.toActor(), grn.value, environmentId, request)
}
