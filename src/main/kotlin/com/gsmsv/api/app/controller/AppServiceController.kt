package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.ServiceDetailResponse
import com.gsmsv.api.app.dto.ServiceSummaryResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppServiceQueryService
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
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/apps/{app_grn}/services")
class AppServiceController(
    private val loader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val queryService: AppServiceQueryService,
) {
    /** 8.40 서비스 목록. 개인 본인·팀 팀원 전원이 본다 */
    @RequirePermission(Action.VIEW)
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<ServiceSummaryResponse> {
        val app = loader.load(user.toActor(), grn.value, Action.VIEW, appReader)
        return queryService.list(app, page)
    }

    /** 8.41 서비스 상세. 실제 부모 앱이 요청의 앱과 다른 서비스 id는 로더가 404를 낸다 */
    @RequirePermission(Action.VIEW)
    @GetMapping("/{service_id}")
    fun get(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
    ): ServiceDetailResponse {
        val actor = user.toActor()
        val loaded = subResourceLoader.load(actor, grn.value, serviceId, Action.VIEW, appReader, serviceReader)
        return queryService.get(actor, loaded.parent, loaded.child)
    }
}
