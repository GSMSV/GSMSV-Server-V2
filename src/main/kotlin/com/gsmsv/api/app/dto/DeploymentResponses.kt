package com.gsmsv.api.app.dto

import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStep
import java.time.Instant

/** 8.21 배포 기록 목록 항목. 계약 `DeploymentSummary` */
data class DeploymentSummaryResponse(
    val id: String,
    val serviceId: String,
    val envId: String,
    val status: String,
    val skipReason: String?,
    val trigger: String,
    val commit: DeploymentCommitResponse?,
    val image: String?,
    val sender: DeploymentSenderResponse,
    val createdAt: Instant,
) {
    companion object {
        fun from(
            deployment: Deployment,
            senderName: String?,
        ) = DeploymentSummaryResponse(
            id = deployment.id,
            serviceId = deployment.serviceId,
            envId = deployment.environmentId,
            status = deployment.status.value,
            skipReason = null,
            trigger = deployment.trigger.value,
            commit = DeploymentCommitResponse.of(deployment),
            image = deployment.image,
            sender = DeploymentSenderResponse.of(senderName),
            createdAt = deployment.createdAt,
        )
    }
}

/** 8.22 배포 기록 상세. 계약 `DeploymentDetail`. 승인은 2차라 [approval]은 항상 null이다 */
data class DeploymentDetailResponse(
    val id: String,
    val serviceId: String,
    val envId: String,
    val status: String,
    val skipReason: String?,
    val trigger: String,
    val commit: DeploymentCommitResponse?,
    val image: String?,
    val sender: DeploymentSenderResponse,
    val steps: List<DeploymentStepResponse>,
    val approval: Any?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(
            deployment: Deployment,
            senderName: String?,
        ) = DeploymentDetailResponse(
            id = deployment.id,
            serviceId = deployment.serviceId,
            envId = deployment.environmentId,
            status = deployment.status.value,
            skipReason = null,
            trigger = deployment.trigger.value,
            commit = DeploymentCommitResponse.of(deployment),
            image = deployment.image,
            sender = DeploymentSenderResponse.of(senderName),
            steps = deployment.steps.map(DeploymentStepResponse::from),
            approval = null,
            createdAt = deployment.createdAt,
            updatedAt = deployment.updatedAt,
        )
    }
}

/** 콘솔 배포는 커밋 SHA만 저장한다. 메시지·브랜치는 GitHub push 배포가 생기면 채운다 */
data class DeploymentCommitResponse(
    val sha: String,
    val message: String?,
    val branch: String?,
) {
    companion object {
        fun of(deployment: Deployment): DeploymentCommitResponse? = deployment.commitSha?.let { DeploymentCommitResponse(it, null, null) }
    }
}

/** 지금 배포는 모두 콘솔에서 시작해 GitHub 로그인이 없다. 탈퇴한 사용자면 이름도 null이다 */
data class DeploymentSenderResponse(
    val githubLogin: String?,
    val gsmsvName: String?,
) {
    companion object {
        fun of(gsmsvName: String?) = DeploymentSenderResponse(null, gsmsvName)
    }
}

data class DeploymentStepResponse(
    val name: String,
    val status: String,
    val builder: String?,
    val startedAt: Instant?,
    val finishedAt: Instant?,
    val durationSeconds: Long?,
) {
    companion object {
        fun from(step: DeploymentStep) =
            DeploymentStepResponse(
                name = step.name.value,
                status = step.status.value,
                builder = step.builder?.value,
                startedAt = step.startedAt,
                finishedAt = step.finishedAt,
                durationSeconds = step.durationSeconds,
            )
    }
}
