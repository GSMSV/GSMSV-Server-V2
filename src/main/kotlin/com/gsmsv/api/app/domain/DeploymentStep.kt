package com.gsmsv.api.app.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import java.time.Duration
import java.time.Instant

/**
 * 배포 기록의 단계 하나 (Contracts-V2 `openapi/app-deployment.yaml` `DeploymentStep`).
 * 상태는 빌드 러너가 바꾼다. 1차는 러너가 없어 만든 때 상태 그대로다
 */
@Embeddable
class DeploymentStep(
    @Enumerated(EnumType.STRING)
    @Column(name = "name", nullable = false, updatable = false, length = 10)
    val name: DeploymentStepName,
    status: DeploymentStepStatus,
) {
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 12)
    final var status: DeploymentStepStatus = status
        private set

    @Enumerated(EnumType.STRING)
    @Column(name = "builder", length = 10)
    final var builder: DeploymentBuilder? = null
        private set

    @Column(name = "started_at")
    final var startedAt: Instant? = null
        private set

    @Column(name = "finished_at")
    final var finishedAt: Instant? = null
        private set

    /** 끝난 단계만 초 단위로 돌려준다 */
    val durationSeconds: Long?
        get() {
            val started = startedAt ?: return null
            val finished = finishedAt ?: return null
            return Duration.between(started, finished).seconds.coerceAtLeast(0)
        }
}

/** 응답의 `steps`는 이 선언 순서다 */
enum class DeploymentStepName(
    val value: String,
) {
    CI("ci"),
    APPROVAL("approval"),
    BUILD("build"),
    PRE_DEPLOY("pre_deploy"),
    DEPLOY("deploy"),
}

enum class DeploymentStepStatus(
    val value: String,
) {
    PENDING("pending"),
    RUNNING("running"),
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    SKIPPED("skipped"),
    NOT_REQUIRED("not_required"),
}

enum class DeploymentBuilder(
    val value: String,
) {
    DOCKERFILE("dockerfile"),
    AUTO("auto"),
}
