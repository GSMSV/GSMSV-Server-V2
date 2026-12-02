package com.gsmsv.api.webhook.repository

import com.gsmsv.api.webhook.domain.GitHubWebhookDecision
import com.gsmsv.api.webhook.domain.GitHubWebhookDelivery
import com.gsmsv.api.webhook.domain.GitHubWebhookResult
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface GitHubWebhookDeliveryRepository : JpaRepository<GitHubWebhookDelivery, String> {
    @Modifying
    @Query(
        value = """
            insert into github_webhook_deliveries (delivery_id, result, decision, created_at)
            values (:deliveryId, :result, :decision, now())
            on conflict (delivery_id) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("deliveryId") deliveryId: String,
        @Param("result") result: String,
        @Param("decision") decision: String,
    ): Int

    @Modifying
    @Query(
        value = """
            update github_webhook_deliveries
            set result = :result, decision = :decision
            where delivery_id = :deliveryId
        """,
        nativeQuery = true,
    )
    fun updateResult(
        @Param("deliveryId") deliveryId: String,
        @Param("result") result: String,
        @Param("decision") decision: String,
    ): Int
}
