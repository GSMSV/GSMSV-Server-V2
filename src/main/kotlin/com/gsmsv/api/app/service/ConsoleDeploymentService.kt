package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceStatus
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.dto.DeploymentOperationResource
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.lifecycle.LifecycleStatus
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 8.19 콘솔에서 배포 (Contracts-V2 `openapi/app-deployment.yaml`).
 *
 * 콘솔에서 권한 있는 사람이 직접 하는 배포라 승인 없이 접수한다. 접수·배포 기록·작업 등록까지만 하고,
 * 실제 빌드·배포는 빌드 러너가 생긴 뒤 `deployment.create` 작업에 연결한다 (압축 파일 배포와 같은 자리)
 */
@Service
class ConsoleDeploymentService(
    private val cellQueryService: AppCellQueryService,
    private val deploymentRepository: DeploymentRepository,
    private val operationService: OperationService,
    private val githubConnectionQueryService: GithubConnectionQueryService,
    private val retentionService: DeploymentRetentionService,
    transactionManager: PlatformTransactionManager,
) {
    private val saveTransaction = TransactionTemplate(transactionManager)

    /**
     * [app]과 [service]는 하위 자원 로더가 돌려준 값이어야 한다. 환경은 같은 앱 소속인지 여기서 확인한다.
     * 같은 칸에 끝나지 않은 배포가 있어도 새 배포를 queued로 더하고 앞의 배포를 취소하지 않는다 (차례대로 처리한다).
     *
     * GitHub 호출을 기다리는 동안 DB 커넥션을 잡지 않도록, 커밋을 정한 뒤 기록 저장과 작업 등록만 한 트랜잭션으로 묶는다
     */
    fun deploy(
        app: App,
        service: AppService,
        environmentId: String,
        commit: String?,
        createdBy: String,
    ): OperationAcceptedResponse<DeploymentOperationResource> {
        val environment = cellQueryService.loadEnvironment(app, environmentId)
        cellQueryService.loadCell(service, environment)
        if (app.isSuspended) throw BusinessException(ErrorCode.APP_SUSPENDED)
        if (app.lifecycleStatus == LifecycleStatus.DELETING ||
            service.status == AppServiceStatus.DELETING
        ) {
            throw BusinessException(ErrorCode.CONFLICT)
        }

        val deployment =
            when (val source = service.source) {
                is AppServiceSource.Github -> {
                    newDeployment(app, service, environment, createdBy, commitSha = resolveCommit(app, source, environment, commit))
                }

                is AppServiceSource.Image -> {
                    if (commit != null) throw invalidCommit("이미지 소스는 커밋을 고를 수 없습니다.")
                    newDeployment(app, service, environment, createdBy, image = source.image)
                }

                AppServiceSource.Archive -> {
                    throw BusinessException(
                        ErrorCode.SOURCE_TYPE_MISMATCH,
                        details = mapOf("expected" to listOf("github", "image"), "actual" to "archive"),
                    )
                }
            }
        return requireNotNull(
            saveTransaction.execute {
                val saved = deploymentRepository.save(deployment)
                val operation = operationService.register(OperationType.DEPLOYMENT_CREATE, app, saved, createdBy)
                retentionService.trim(service.id, environment.id)
                OperationAcceptedResponse.of(operation, DeploymentOperationResource.from(saved))
            },
        )
    }

    /** 고른 커밋이 없으면 환경 브랜치 최신 커밋을 쓴다. 고른 커밋은 그 브랜치에 있어야 한다 (다른 저장소·브랜치의 커밋을 빌드하지 않게) */
    private fun resolveCommit(
        app: App,
        source: AppServiceSource.Github,
        environment: AppEnvironment,
        commit: String?,
    ): String {
        val branch = environment.branch ?: throw noBranch(environment)

        fun branchHead() =
            githubConnectionQueryService.findBranchHead(source.connectionId, app.owner, source.repo, branch)
                ?: throw noBranch(environment)

        if (commit == null) return branchHead()
        if (!githubConnectionQueryService.isCommitOnBranch(source.connectionId, app.owner, source.repo, branch, commit)) {
            // 브랜치가 GitHub에 없어도 커밋 확인은 false다. 그때는 커밋이 아니라 브랜치를 다시 골라야 한다
            branchHead()
            throw invalidCommit("연결한 저장소의 환경 브랜치에 없는 커밋입니다.")
        }
        return commit
    }

    private fun newDeployment(
        app: App,
        service: AppService,
        environment: AppEnvironment,
        createdBy: String,
        commitSha: String? = null,
        image: String? = null,
    ) = Deployment(
        id = IdGenerator.subResourceId(SubResourceType.DEPLOYMENT),
        appId = app.id,
        serviceId = service.id,
        environmentId = environment.id,
        trigger = DeploymentTrigger.CONSOLE,
        archiveKey = null,
        createdBy = createdBy,
        commitSha = commitSha,
        image = image,
    )

    private fun noBranch(environment: AppEnvironment): BusinessException =
        BusinessException(ErrorCode.ENV_BRANCH_NOT_SET, details = mapOf("env_id" to environment.id))

    private fun invalidCommit(reason: String): BusinessException =
        BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail("commit", reason))))
}
