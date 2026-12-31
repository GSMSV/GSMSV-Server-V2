package com.gsmsv.api.app.service

import com.gsmsv.api.app.config.ArchiveDeploymentProperties
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceStatus
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.dto.DeploymentOperationResource
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.app.storage.ArchiveStorage
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.multipart.MultipartFile

/**
 * 8.11 압축 파일 올려 배포 (Contracts-V2 `openapi/app-deployment.yaml`).
 *
 * 접수·파일 저장·배포 기록·작업 등록까지만 한다. 실제 빌드는 빌드 러너가 생긴 뒤 `deployment.create` 작업에 연결한다
 */
@Service
class ArchiveDeploymentService(
    private val cellQueryService: AppCellQueryService,
    private val deploymentRepository: DeploymentRepository,
    private val operationService: OperationService,
    private val storage: ArchiveStorage,
    private val properties: ArchiveDeploymentProperties,
    private val retentionService: DeploymentRetentionService,
) {
    /** [app]과 [service]는 하위 자원 로더가 돌려준 값이어야 한다. 환경은 같은 앱 소속인지 여기서 확인한다 */
    @Transactional
    fun deploy(
        app: App,
        service: AppService,
        environmentId: String,
        file: MultipartFile?,
        createdBy: String,
    ): OperationAcceptedResponse<DeploymentOperationResource> {
        val environment = cellQueryService.loadEnvironment(app, environmentId)
        cellQueryService.loadCell(service, environment)
        if (service.status == AppServiceStatus.DELETING) throw BusinessException(ErrorCode.CONFLICT)
        requireArchiveSource(service.source)
        if (file == null || file.isEmpty) throw invalidFile("압축 파일을 올려야 합니다.")
        val format = ArchiveFormat.of(file.originalFilename) ?: throw invalidFile("zip 또는 tar.gz 파일만 올릴 수 있습니다.")
        if (file.size > properties.maxFileSize.toBytes()) throw BusinessException(ErrorCode.PAYLOAD_TOO_LARGE)

        val deploymentId = IdGenerator.subResourceId(SubResourceType.DEPLOYMENT)
        val key = deploymentId + format.extension
        file.inputStream.use { storage.write(key, it) }
        try {
            deleteOnRollback(key)
            val deployment =
                deploymentRepository.save(
                    Deployment(
                        id = deploymentId,
                        appId = app.id,
                        serviceId = service.id,
                        environmentId = environment.id,
                        trigger = DeploymentTrigger.ARCHIVE,
                        archiveKey = key,
                        createdBy = createdBy,
                    ),
                )
            val operation = operationService.register(OperationType.DEPLOYMENT_CREATE, app, deployment, createdBy)
            retentionService.trim(service.id, environment.id)
            return OperationAcceptedResponse.of(operation, DeploymentOperationResource.from(deployment))
        } catch (exception: RuntimeException) {
            storage.delete(key)
            throw exception
        }
    }

    private fun requireArchiveSource(source: AppServiceSource) {
        val actual =
            when (source) {
                is AppServiceSource.Github -> "github"
                is AppServiceSource.Image -> "image"
                AppServiceSource.Archive -> return
            }
        throw BusinessException(
            ErrorCode.SOURCE_TYPE_MISMATCH,
            details = mapOf("expected" to listOf("archive"), "actual" to actual),
        )
    }

    // 메서드 안에서 실패하면 위 catch가 지우고, 커밋이 실패하면 여기서 지운다. 기록 없는 파일이 남지 않게 한다
    private fun deleteOnRollback(key: String) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) storage.delete(key)
                }
            },
        )
    }

    private fun invalidFile(reason: String): BusinessException =
        BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail("file", reason))))

    /** 확장자만 본다. 내용은 서버에서 열지 않는다 (압축 해제 경로 탈출을 피한다) */
    private enum class ArchiveFormat(
        val extension: String,
    ) {
        ZIP(".zip"),
        TAR_GZ(".tar.gz"),
        ;

        companion object {
            fun of(filename: String?): ArchiveFormat? {
                val lower = filename?.lowercase() ?: return null
                return entries.find { lower.endsWith(it.extension) && lower.length > it.extension.length }
            }
        }
    }
}
