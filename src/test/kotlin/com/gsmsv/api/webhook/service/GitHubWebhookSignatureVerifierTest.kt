package com.gsmsv.api.webhook.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.webhook.config.GitHubWebhookProperties
import org.junit.jupiter.api.Test
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GitHubWebhookSignatureVerifierTest {
    private val body = "{\"ok\":true}".toByteArray()

    @Test
    fun `현재와 이전 secret 모두 서명을 검증한다`() {
        val verifier = GitHubWebhookSignatureVerifier(GitHubWebhookProperties("current", "previous"))

        verifier.verify(body, signature("current"))
        verifier.verify(body, signature("previous"))
    }

    @Test
    fun `비밀 설정이 없으면 서비스 불가 오류를 돌려준다`() {
        val verifier = GitHubWebhookSignatureVerifier(GitHubWebhookProperties())

        assertEquals(
            ErrorCode.GITHUB_WEBHOOK_NOT_CONFIGURED,
            assertFailsWith<BusinessException> { verifier.verify(body, signature("secret")) }.errorCode,
        )
    }

    @Test
    fun `잘못된 서명은 거부한다`() {
        val verifier = GitHubWebhookSignatureVerifier(GitHubWebhookProperties("secret"))

        assertEquals(
            ErrorCode.GITHUB_WEBHOOK_SIGNATURE_INVALID,
            assertFailsWith<BusinessException> { verifier.verify(body, "sha256=${"0".repeat(64)}") }.errorCode,
        )
    }

    private fun signature(secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body))
    }
}
