package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.CreateServiceRequest
import com.gsmsv.api.app.dto.ServiceCreatedResponse
import com.gsmsv.api.app.dto.ServiceDetailResponse
import com.gsmsv.api.app.dto.ServiceOperationResource
import com.gsmsv.api.app.dto.ServiceSummaryResponse
import com.gsmsv.api.app.dto.UpdateServiceRequest
import com.gsmsv.api.app.dto.UpdateServiceResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppServiceCommandService
import com.gsmsv.api.app.service.AppServiceQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/apps/{app_grn}/services")
class AppServiceController(
    private val loader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val queryService: AppServiceQueryService,
    private val commandService: AppServiceCommandService,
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

    /** 8.8 서비스 만들기. 개인 본인, 팀 팀장·DevOps */
    @RequirePermission(Action.CREATE)
    @Idempotent
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @Valid @RequestBody request: CreateServiceRequest,
    ): ServiceCreatedResponse = commandService.create(user.toActor(), grn.value, request)

    /** 8.9 서비스 수정. 개인 본인, 팀 팀장·DevOps */
    @RequirePermission(Action.UPDATE)
    @PatchMapping("/{service_id}")
    fun update(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @Valid @RequestBody request: UpdateServiceRequest,
    ): UpdateServiceResponse = commandService.update(user.toActor(), grn.value, serviceId, request)

    /** 8.10 서비스 삭제. 개인 본인, 팀 팀장·DevOps. `X-Confirm-Name`이 서비스 이름과 같아야 한다 */
    @RequirePermission(Action.DELETE)
    @Idempotent
    @DeleteMapping("/{service_id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun delete(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @RequestHeader(ConfirmationHeaders.NAME_HEADER, required = false) confirmName: String?,
    ): OperationAcceptedResponse<ServiceOperationResource> =
        commandService.beginDeletion(user.toActor(), grn.value, serviceId, confirmName, user.userId)
}
