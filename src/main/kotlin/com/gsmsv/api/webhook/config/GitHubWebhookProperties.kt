package com.gsmsv.api.webhook.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("gsmsv.github-webhook")
data class GitHubWebhookProperties(
    val secret: String = "",
    val previousSecret: String = "",
)
