package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.dto.DeploymentDetailResponse
import com.gsmsv.api.app.dto.DeploymentSummaryResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.DeploymentResourceReader
import com.gsmsv.api.app.service.DeploymentFilter
import com.gsmsv.api.app.service.DeploymentQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import jakarta.validation.Valid
import org.springframework.core.io.ByteArrayResource
import org.springframework.core.io.Resource
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets

/** 8.21~8.23 배포 기록 목록·상세·빌드 로그. 개인 본인 / 팀 팀원 전원이 본다 */
@RestController
@RequestMapping("/api/v2/apps/{app_grn}/deployments")
class AppDeploymentQueryController(
    private val loader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val deploymentReader: DeploymentResourceReader,
    private val queryService: DeploymentQueryService,
) {
    /** 8.21 배포 기록 목록. 최신 순이다 */
    @RequirePermission(Action.VIEW)
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @RequestParam("service_id", required = false) serviceId: String?,
        @RequestParam("env_id", required = false) environmentId: String?,
        @RequestParam(required = false) status: String?,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<DeploymentSummaryResponse> {
        // 필터 형식은 DB를 읽기 전에 검사한다
        val filter =
            DeploymentFilter(
                serviceId = serviceId?.also { IdParser.parseSubResourceId(it, SubResourceType.SERVICE) },
                environmentId = environmentId?.also { IdParser.parseSubResourceId(it, SubResourceType.ENVIRONMENT) },
                status = status?.let(::parseStatus),
            )
        val app = loader.load(user.toActor(), grn.value, Action.VIEW, appReader)
        return queryService.list(app, filter, page)
    }

    /** 8.22 배포 기록 상세. 다른 앱의 배포 id면 로더가 404를 낸다 */
    @RequirePermission(Action.VIEW)
    @GetMapping("/{deployment_id}")
    fun get(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("deployment_id") deploymentId: String,
    ): DeploymentDetailResponse {
        val loaded = subResourceLoader.load(user.toActor(), grn.value, deploymentId, Action.VIEW, appReader, deploymentReader)
        return queryService.get(loaded.child)
    }

    /** 8.23 빌드 로그. 로그가 아직 없으면 빈 본문으로 200이다 */
    @RequirePermission(Action.VIEW)
    @GetMapping("/{deployment_id}/build-logs")
    fun buildLogs(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("deployment_id") deploymentId: String,
    ): ResponseEntity<Resource> {
        val loaded = subResourceLoader.load(user.toActor(), grn.value, deploymentId, Action.VIEW, appReader, deploymentReader)
        val log = queryService.findBuildLog(loaded.child) ?: ByteArrayResource(ByteArray(0))
        return ResponseEntity.ok().contentType(TEXT_PLAIN_UTF8).body(log)
    }

    /** @throws BusinessException 계약의 상태 값이 아니면 400 `VALIDATION_FAILED` */
    private fun parseStatus(value: String): DeploymentStatus =
        DeploymentStatus.entries.find { it.value == value }
            ?: throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("status", "배포 기록 상태 값이 아닙니다."))),
            )

    private companion object {
        val TEXT_PLAIN_UTF8 = MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8)
    }
}
