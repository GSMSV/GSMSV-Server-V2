package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.app.storage.ArchiveStorage
import com.gsmsv.api.app.storage.BuildLogStorage
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

private val logger = KotlinLogging.logger {}

/**
 * 칸(서비스 × 환경)마다 배포 기록을 최근 [KEEP_PER_CELL]개만 둔다 (Contracts-V2 `openapi/app-deployment.yaml` "보관").
 *
 * 새 기록을 만드는 트랜잭션 안에서 부른다. 상태와 관계없이 오래된 것부터 지우고,
 * 그 기록의 압축 파일·빌드 로그는 커밋한 뒤에 지운다 (롤백되면 파일이 남아 있어야 한다).
 * 이미지는 아직 레지스트리에 올리는 러너가 없어 지울 것이 없다
 */
@Service
class DeploymentRetentionService(
    private val deploymentRepository: DeploymentRepository,
    private val archiveStorage: ArchiveStorage,
    private val buildLogStorage: BuildLogStorage,
) {
    @Transactional(propagation = Propagation.MANDATORY)
    fun trim(
        serviceId: String,
        environmentId: String,
    ) {
        // 방금 저장한 기록도 목록에 들어가도록 먼저 내보낸다
        deploymentRepository.flush()
        val expired = deploymentRepository.findAllInCellNewestFirst(serviceId, environmentId).drop(KEEP_PER_CELL)
        if (expired.isEmpty()) return
        deploymentRepository.deleteAll(expired)
        deleteFilesAfterCommit(expired)
    }

    private fun deleteFilesAfterCommit(expired: List<Deployment>) {
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() {
                    expired.forEach(::deleteFiles)
                }
            },
        )
    }

    // 파일 하나를 못 지워도 다른 기록의 정리와 응답을 막지 않는다
    private fun deleteFiles(deployment: Deployment) {
        runCatching {
            deployment.archiveKey?.let(archiveStorage::delete)
            buildLogStorage.delete(deployment.id)
        }.onFailure { logger.warn(it) { "지운 배포 기록의 파일을 정리하지 못했습니다. deploymentId=${deployment.id}" } }
    }

    companion object {
        const val KEEP_PER_CELL = 10
    }
}
