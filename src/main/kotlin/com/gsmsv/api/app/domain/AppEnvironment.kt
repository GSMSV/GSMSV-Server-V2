package com.gsmsv.api.app.domain

import com.gsmsv.api.global.authorization.SubResource
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "app_environments")
class AppEnvironment(
    @Id
    @Column(length = 12, nullable = false)
    override val id: String,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "app_id", nullable = false, updatable = false)
    val app: App,
    @Column(nullable = false, length = 30)
    val name: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    val kind: AppEnvironmentKind = AppEnvironmentKind.STANDARD,
    @Column(columnDefinition = "text")
    val branch: String? = null,
    @Column(name = "auto_deploy", nullable = false)
    val autoDeploy: Boolean = true,
    @Column(name = "wait_for_ci", nullable = false)
    val waitForCi: Boolean = false,
    initialCreatedAt: Instant = Instant.now(),
) : SubResource {
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    override val parentId: String
        get() = app.id

    /** `production`은 지울 수 없다 (23번 자원 이름 규칙, 환경 이름 문자열 비교는 이 안에서만 한다) */
    val canDelete: Boolean
        get() = name != "production"

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }
}
