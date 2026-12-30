package com.gsmsv.api.webhook.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.webhook.domain.GitHubWebhookDecision
import com.gsmsv.api.webhook.domain.GitHubWebhookResult

data class GitHubWebhookResponse(
    @JsonProperty("delivery_id")
    val deliveryId: String,
    val duplicate: Boolean,
    val result: String,
    val decision: String,
) {
    companion object {
        fun create(
            deliveryId: String,
            duplicate: Boolean,
            result: GitHubWebhookResult,
            decision: GitHubWebhookDecision,
        ) = GitHubWebhookResponse(deliveryId, duplicate, result.name.lowercase(), decision.name.lowercase())
    }
}
