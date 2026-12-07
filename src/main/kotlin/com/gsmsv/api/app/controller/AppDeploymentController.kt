package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.CreateConsoleDeploymentRequest
import com.gsmsv.api.app.dto.DeploymentOperationResource
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.ArchiveDeploymentService
import com.gsmsv.api.app.service.ConsoleDeploymentService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/** 8.11 압축 파일 올려 배포, 8.19 콘솔에서 배포. 서비스 id는 로더로, 환경 id는 같은 앱 소속인지 배포 서비스가 확인한다 */
@RestController
@RequestMapping("/api/v2/apps/{app_grn}/services/{service_id}/envs/{env_id}")
class AppDeploymentController(
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val archiveDeploymentService: ArchiveDeploymentService,
    private val consoleDeploymentService: ConsoleDeploymentService,
) {
    /** 개인 본인 / 팀 팀장·DevOps. 콘솔에서 직접 하는 배포라 승인이 필요 없다 */
    @RequirePermission(Action.CREATE)
    @PostMapping("/archive", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun deployArchive(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @PathVariable("env_id") environmentId: String,
        // 파트가 없을 때도 계약의 VALIDATION_FAILED로 답하려고 선택으로 받고 서비스에서 검사한다
        @RequestPart("file", required = false) file: MultipartFile?,
    ): OperationAcceptedResponse<DeploymentOperationResource> {
        val loaded = subResourceLoader.load(user.toActor(), grn.value, serviceId, Action.CREATE, appReader, serviceReader)
        return archiveDeploymentService.deploy(loaded.parent, loaded.child, environmentId, file, user.userId)
    }

    /** 개인 본인 / 팀 팀장·DevOps. 같은 멱등 키로 다시 부르면 처음 응답(같은 배포 id)을 돌려준다 */
    @RequirePermission(Action.CREATE)
    @Idempotent
    @PostMapping("/deployments")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun deployFromConsole(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @PathVariable("env_id") environmentId: String,
        // 본문을 비우면 환경 브랜치 최신 커밋으로 배포한다
        @Valid @RequestBody(required = false) request: CreateConsoleDeploymentRequest?,
    ): OperationAcceptedResponse<DeploymentOperationResource> {
        val loaded = subResourceLoader.load(user.toActor(), grn.value, serviceId, Action.CREATE, appReader, serviceReader)
        return consoleDeploymentService.deploy(loaded.parent, loaded.child, environmentId, request?.commit, user.userId)
    }
}
