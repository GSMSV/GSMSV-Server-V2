package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.dto.DeploymentDetailResponse
import com.gsmsv.api.app.dto.DeploymentSummaryResponse
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.app.storage.BuildLogStorage
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.user.service.UserService
import org.springframework.core.io.Resource
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 8.21 목록에서 거를 조건. 형식은 controller가 검사한다 */
data class DeploymentFilter(
    val serviceId: String? = null,
    val environmentId: String? = null,
    val status: DeploymentStatus? = null,
)

/** 8.21~8.23 배포 기록 보기 (Contracts-V2 `openapi/app-deployment.yaml`) */
@Service
class DeploymentQueryService(
    private val deploymentRepository: DeploymentRepository,
    private val buildLogStorage: BuildLogStorage,
    private val userService: UserService,
) {
    /** [app]은 로더가 돌려준 값이어야 한다. 이 앱에 없는 서비스·환경 id로 거르면 빈 목록이다 */
    @Transactional(readOnly = true)
    fun list(
        app: App,
        filter: DeploymentFilter,
        page: CursorPageRequest,
    ): CursorPage<DeploymentSummaryResponse> {
        val cursor = page.decodedCursor()
        val rows =
            deploymentRepository.findPage(
                appId = app.id,
                serviceId = filter.serviceId,
                environmentId = filter.environmentId,
                status = filter.status,
                cursorCreatedAt = cursor?.createdAt,
                cursorId = cursor?.id,
                pageable = PageRequest.of(0, page.limit + 1),
            )
        // 한 장의 보낸 사람을 한 번에 찾는다
        val names = userService.findActiveNamesByIds(rows.take(page.limit).map { it.createdBy }.toSet())
        return CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }) { DeploymentSummaryResponse.from(it, names[it.createdBy]) }
    }

    /** [deployment]는 하위 자원 로더가 돌려준 값이어야 한다. 로더가 단계까지 읽어 둔다 */
    fun get(deployment: Deployment): DeploymentDetailResponse {
        val name = userService.findActiveNamesByIds(setOf(deployment.createdBy))[deployment.createdBy]
        return DeploymentDetailResponse.from(deployment, name)
    }

    /** 로그가 아직 없으면 null이다. 비밀 변수 값은 러너가 가린 뒤 저장한 것이다 */
    fun findBuildLog(deployment: Deployment): Resource? = buildLogStorage.find(deployment.id)
}
