package com.gsmsv.api.app.domain

import com.gsmsv.api.global.authorization.SubResource
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

/**
 * 배포 기록(`deployment-…`). 칸(서비스 × 환경) 하나에 대한 배포 한 번이다 (Contracts-V2 `openapi/app-deployment.yaml`).
 *
 * 앱·서비스·환경은 외래 키로만 잇는다. 세 칸이 겹치는 복합 외래 키를 JPA 연관관계로 옮기면 같은 열을 두 번 매핑하게 된다.
 */
@Entity
@Table(name = "app_deployments")
class Deployment(
    @Id
    @Column(length = 19, nullable = false)
    override val id: String,
    @Column(name = "app_id", nullable = false, updatable = false, length = 16)
    val appId: String,
    @Column(name = "service_id", nullable = false, updatable = false, length = 16)
    val serviceId: String,
    @Column(name = "environment_id", nullable = false, updatable = false, length = 12)
    val environmentId: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, updatable = false, length = 8)
    val trigger: DeploymentTrigger,
    @Column(name = "archive_key", updatable = false, length = 64)
    val archiveKey: String?,
    @Column(name = "created_by", nullable = false, updatable = false, length = 17)
    val createdBy: String,
    @Column(name = "commit_sha", updatable = false, length = 40)
    val commitSha: String? = null,
    @Column(updatable = false, columnDefinition = "text")
    val image: String? = null,
    initialCreatedAt: Instant = Instant.now(),
) : SubResource {
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 9)
    final var status: DeploymentStatus = DeploymentStatus.QUEUED
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    override val parentId: String
        get() = appId

    init {
        require(trigger != DeploymentTrigger.ARCHIVE || archiveKey != null) { "압축 파일 배포에는 저장한 파일 키가 필요합니다." }
        require(trigger != DeploymentTrigger.CONSOLE || (commitSha == null) != (image == null)) {
            "콘솔 배포에는 커밋과 이미지 중 하나만 있어야 합니다."
        }
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }
}

enum class DeploymentTrigger(
    val value: String,
) {
    ARCHIVE("archive"),
    CONSOLE("console"),
}

/** 1차 서버 구현은 빌드 러너가 없어 항상 [QUEUED]다. 나머지 값은 러너가 생기면 쓴다 */
enum class DeploymentStatus(
    val value: String,
) {
    QUEUED("queued"),
    BUILDING("building"),
    DEPLOYING("deploying"),
    SUCCEEDED("succeeded"),
    FAILED("failed"),
}
