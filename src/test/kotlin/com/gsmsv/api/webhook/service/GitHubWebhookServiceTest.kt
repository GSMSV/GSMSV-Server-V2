package com.gsmsv.api.webhook.service

import com.gsmsv.api.app.service.AppServiceQueryService
import com.gsmsv.api.app.service.GitHubWebhookTarget
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Decision
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.service.UserConnectionService
import com.gsmsv.api.webhook.config.GitHubWebhookProperties
import com.gsmsv.api.webhook.domain.GitHubWebhookDecision
import com.gsmsv.api.webhook.domain.GitHubWebhookDelivery
import com.gsmsv.api.webhook.domain.GitHubWebhookResult
import com.gsmsv.api.webhook.repository.GitHubWebhookDeliveryRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.util.HexFormat
import java.util.Optional
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals

class GitHubWebhookServiceTest {
    private val deliveries = mockk<GitHubWebhookDeliveryRepository>()
    private val apps = mockk<AppServiceQueryService>()
    private val users = mockk<UserConnectionService>()
    private val policy = mockk<AuthorizationPolicy>()
    private val audit = mockk<AuthorizationAuditLogger>(relaxed = true)
    private val teams = mockk<TeamService>()
    private val notifications = mockk<NotificationSender>(relaxed = true)
    private val secret = "webhook-test-secret"
    private val service =
        GitHubWebhookService(
            GitHubWebhookSignatureVerifier(GitHubWebhookProperties(secret)),
            GitHubPushPayloadParser(
                tools.jackson.databind.json.JsonMapper
                    .builder()
                    .build(),
            ),
            deliveries,
            apps,
            users,
            policy,
            audit,
            teams,
            notifications,
        )

    @Test
    fun `unknown actor is recorded and owners are notified once for duplicate delivery`() {
        val deliveryId = "72d3162e-cc78-11e3-81ab-4c9367dc0958"
        val stored = GitHubWebhookDelivery(deliveryId, GitHubWebhookResult.UNKNOWN_ACTOR, GitHubWebhookDecision.NO_DEPLOY)
        every { deliveries.findById(deliveryId) } returnsMany listOf(Optional.of(stored), Optional.of(stored))
        every { deliveries.insertIfAbsent(deliveryId, "IGNORED", "NO_DEPLOY") } returns 1 andThen 0
        every { deliveries.updateResult(deliveryId, "UNKNOWN_ACTOR", "NO_DEPLOY") } returns 1
        every { apps.findGitHubWebhookTargets("owner/repo") } returns
            listOf(GitHubWebhookTarget("app-0123456789ab", Owner.User("user-0123456789ab")))
        every { users.findActorByExternalId(ConnectionProvider.GITHUB, "987654") } returns null

        val first = receive(deliveryId)
        val duplicate = receive(deliveryId)

        assertEquals("unknown_actor", first.result)
        assertEquals(false, first.duplicate)
        assertEquals(true, duplicate.duplicate)
        verify(exactly = 1) { notifications.send(Owner.User("user-0123456789ab"), any()) }
        verify(exactly = 1) { apps.findGitHubWebhookTargets("owner/repo") }
        verify(exactly = 1) { users.findActorByExternalId(any(), any()) }
        verify(exactly = 1) { deliveries.updateResult(deliveryId, "UNKNOWN_ACTOR", "NO_DEPLOY") }
    }

    @Test
    fun `팀 일반 구성원은 승인이 필요하지만 승인이나 알림을 생성하지 않는다`() {
        val deliveryId = "72d3162e-cc78-11e3-81ab-4c9367dc0959"
        val stored = GitHubWebhookDelivery(deliveryId, GitHubWebhookResult.LINKED_ACTOR, GitHubWebhookDecision.APPROVAL_REQUIRED)
        every { deliveries.findById(deliveryId) } returns Optional.of(stored)
        every { deliveries.insertIfAbsent(deliveryId, "IGNORED", "NO_DEPLOY") } returns 1
        every { deliveries.updateResult(deliveryId, "LINKED_ACTOR", "APPROVAL_REQUIRED") } returns 1
        every { apps.findGitHubWebhookTargets("owner/repo") } returns
            listOf(GitHubWebhookTarget("app-0123456789ab", Owner.Team("team-0123456789ab")))
        every { users.findActorByExternalId(ConnectionProvider.GITHUB, "987654") } returns UserActor("user-9876543210ab")
        every { policy.decide(UserActor("user-9876543210ab"), Owner.Team("team-0123456789ab"), Action.UPDATE) } returns
            Decision.Forbidden(com.gsmsv.api.global.authorization.Grant.LEADER_OR_DEVOPS, TeamRole.MEMBER)

        val response = receive(deliveryId)

        assertEquals("linked_actor", response.result)
        assertEquals("approval_required", response.decision)
        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    @Test
    fun `앱 접근 불가 actor는 no deploy로 기록한다`() {
        val deliveryId = "72d3162e-cc78-11e3-81ab-4c9367dc0960"
        val stored = GitHubWebhookDelivery(deliveryId, GitHubWebhookResult.LINKED_ACTOR, GitHubWebhookDecision.NO_DEPLOY)
        every { deliveries.findById(deliveryId) } returns Optional.of(stored)
        every { deliveries.insertIfAbsent(deliveryId, "IGNORED", "NO_DEPLOY") } returns 1
        every { deliveries.updateResult(deliveryId, "LINKED_ACTOR", "NO_DEPLOY") } returns 1
        every { apps.findGitHubWebhookTargets("owner/repo") } returns
            listOf(GitHubWebhookTarget("app-0123456789ab", Owner.User("user-other000001")))
        every { users.findActorByExternalId(ConnectionProvider.GITHUB, "987654") } returns UserActor("user-9876543210ab")
        every { policy.decide(UserActor("user-9876543210ab"), Owner.User("user-other000001"), Action.UPDATE) } returns Decision.NotFound

        val response = receive(deliveryId)

        assertEquals("linked_actor", response.result)
        assertEquals("no_deploy", response.decision)
        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    @Test
    fun `동일 delivery 경쟁 요청에서 reservation에 실패하면 판정이나 알림을 반복하지 않는다`() {
        val deliveryId = "72d3162e-cc78-11e3-81ab-4c9367dc0961"
        val stored = GitHubWebhookDelivery(deliveryId, GitHubWebhookResult.LINKED_ACTOR, GitHubWebhookDecision.DEPLOY_ALLOWED)
        every { deliveries.insertIfAbsent(deliveryId, "IGNORED", "NO_DEPLOY") } returns 0
        every { deliveries.findById(deliveryId) } returns Optional.of(stored)

        val response = receive(deliveryId)

        assertEquals("linked_actor", response.result)
        assertEquals("deploy_allowed", response.decision)
        assertEquals(true, response.duplicate)
        verify(exactly = 0) { apps.findGitHubWebhookTargets(any()) }
        verify(exactly = 0) { users.findActorByExternalId(any(), any()) }
        verify(exactly = 0) { policy.decide(any(), any(), any()) }
        verify(exactly = 0) { audit.record(any(), any(), any(), any()) }
        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    private fun receive(deliveryId: String) = service.receive("push", deliveryId, signature(PUSH_BODY), PUSH_BODY)

    private fun signature(body: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body))
    }

    private companion object {
        val PUSH_BODY =
            """{"after":"1111111111111111111111111111111111111111","before":"0000000000000000000000000000000000000000","created":false,"deleted":false,"forced":false,"ref":"refs/heads/main","repository":{"id":123456,"full_name":"owner/repo"},"installation":{"id":654321},"sender":{"id":987654,"login":"contributor"}}"""
                .toByteArray()
    }
}
