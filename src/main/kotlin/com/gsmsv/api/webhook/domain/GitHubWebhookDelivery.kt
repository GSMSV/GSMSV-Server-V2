package com.gsmsv.api.webhook.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "github_webhook_deliveries")
class GitHubWebhookDelivery(
    @Id
    @Column(name = "delivery_id", length = 36, nullable = false)
    val deliveryId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    val result: GitHubWebhookResult,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    val decision: GitHubWebhookDecision,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),
)

enum class GitHubWebhookResult {
    UNKNOWN_ACTOR,
    LINKED_ACTOR,
    IGNORED,
}

enum class GitHubWebhookDecision {
    NO_DEPLOY,
    DEPLOY_ALLOWED,
    APPROVAL_REQUIRED,
}
