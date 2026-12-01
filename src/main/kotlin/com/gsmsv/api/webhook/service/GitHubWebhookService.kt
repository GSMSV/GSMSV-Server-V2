package com.gsmsv.api.webhook.service

import com.gsmsv.api.app.service.AppServiceQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Decision
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.service.UserConnectionService
import com.gsmsv.api.webhook.domain.GitHubWebhookDecision
import com.gsmsv.api.webhook.domain.GitHubWebhookDelivery
import com.gsmsv.api.webhook.domain.GitHubWebhookResult
import com.gsmsv.api.webhook.dto.GitHubWebhookResponse
import com.gsmsv.api.webhook.repository.GitHubWebhookDeliveryRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class GitHubWebhookService(
    private val signatureVerifier: GitHubWebhookSignatureVerifier,
    private val payloadParser: GitHubPushPayloadParser,
    private val deliveryRepository: GitHubWebhookDeliveryRepository,
    private val appServiceQueryService: AppServiceQueryService,
    private val userConnectionService: UserConnectionService,
    private val authorizationPolicy: AuthorizationPolicy,
    private val authorizationAuditLogger: AuthorizationAuditLogger,
    private val teamService: TeamService,
    private val notificationSender: NotificationSender,
) {
    @Transactional
    fun receive(
        event: String,
        deliveryHeader: String,
        signature: String,
        body: ByteArray,
    ): GitHubWebhookResponse {
        signatureVerifier.verify(body, signature)
        val deliveryId =
            runCatching { UUID.fromString(deliveryHeader).toString() }.getOrElse {
                throw BusinessException(ErrorCode.VALIDATION_FAILED)
            }
        val inserted =
            deliveryRepository.insertIfAbsent(
                deliveryId,
                GitHubWebhookResult.IGNORED.name,
                GitHubWebhookDecision.NO_DEPLOY.name,
            )
        if (inserted == 0) {
            val existing = deliveryRepository.findById(deliveryId).orElseThrow { BusinessException(ErrorCode.INTERNAL) }
            return existing.response(duplicate = true)
        }

        val outcome =
            if (event != "push") {
                Outcome(GitHubWebhookResult.IGNORED, GitHubWebhookDecision.NO_DEPLOY, emptyList())
            } else {
                decidePush(payloadParser.parse(body))
            }
        val updated =
            deliveryRepository.updateResult(
                deliveryId,
                outcome.result.name,
                outcome.decision.name,
            )
        if (updated != 1) throw BusinessException(ErrorCode.INTERNAL)
        val persisted = deliveryRepository.findById(deliveryId).orElseThrow { BusinessException(ErrorCode.INTERNAL) }
        outcome.notificationRecipients.forEach { recipient ->
            notificationSender.send(
                Owner.User(recipient),
                NotificationMessage(
                    category = NotificationCategory.RESOURCE_FAILED,
                    title = "알 수 없는 GitHub push",
                    body = "연결되지 않은 GitHub 계정의 push가 감지되었습니다. 연결 상태를 확인해 주세요.",
                ),
            )
        }
        return persisted.response(duplicate = false)
    }

    private fun decidePush(payload: GitHubPushPayload): Outcome {
        if (payload.deleted || !payload.ref.startsWith("refs/heads/")) {
            return Outcome(GitHubWebhookResult.IGNORED, GitHubWebhookDecision.NO_DEPLOY, emptyList())
        }
        val targets = appServiceQueryService.findGitHubWebhookTargets(payload.repository)
        if (targets.isEmpty()) return Outcome(GitHubWebhookResult.IGNORED, GitHubWebhookDecision.NO_DEPLOY, emptyList())

        val actor =
            payload.senderId?.takeUnless { payload.ghostSender }?.let {
                userConnectionService.findActorByExternalId(ConnectionProvider.GITHUB, it)
            }
        if (actor == null) {
            return Outcome(
                GitHubWebhookResult.UNKNOWN_ACTOR,
                GitHubWebhookDecision.NO_DEPLOY,
                targets.flatMap { notificationRecipients(it.owner) }.distinct(),
            )
        }

        val decisions =
            targets.map { target ->
                val decision = authorizationPolicy.decide(actor, target.owner, Action.UPDATE)
                if (decision == Decision.AllowAsAdmin) {
                    authorizationAuditLogger.record(
                        actor,
                        Action.UPDATE,
                        GrnParser.format(target.owner.id, target.appId),
                        decision,
                    )
                }
                decision
            }
        val webhookDecision =
            when {
                decisions.any { it is Decision.Forbidden || it == Decision.TeamNotApproved } -> {
                    GitHubWebhookDecision.APPROVAL_REQUIRED
                }

                decisions.any { it.isAllowed } -> {
                    GitHubWebhookDecision.DEPLOY_ALLOWED
                }

                else -> {
                    GitHubWebhookDecision.NO_DEPLOY
                }
            }
        return Outcome(GitHubWebhookResult.LINKED_ACTOR, webhookDecision, emptyList())
    }

    private fun notificationRecipients(owner: Owner): List<String> =
        when (owner) {
            is Owner.User -> listOf(owner.id)
            is Owner.Team -> teamService.findWebhookAlertRecipientUserIds(owner.id)
        }

    private data class Outcome(
        val result: GitHubWebhookResult,
        val decision: GitHubWebhookDecision,
        val notificationRecipients: List<String>,
    )

    private fun GitHubWebhookDelivery.response(duplicate: Boolean) = GitHubWebhookResponse.create(deliveryId, duplicate, result, decision)
}
