package com.gsmsv.api.webhook.controller

import com.gsmsv.api.global.authorization.Public
import com.gsmsv.api.webhook.dto.GitHubWebhookResponse
import com.gsmsv.api.webhook.service.GitHubWebhookService
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/webhooks/github")
class GitHubWebhookController(
    private val service: GitHubWebhookService,
) {
    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    @Public
    fun receive(
        @RequestHeader("X-GitHub-Event") event: String,
        @RequestHeader("X-GitHub-Delivery") deliveryId: String,
        @RequestHeader("X-Hub-Signature-256") signature: String,
        @RequestBody body: ByteArray,
    ): GitHubWebhookResponse = service.receive(event, deliveryId, signature, body)
}
