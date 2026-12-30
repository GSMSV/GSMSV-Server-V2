package com.gsmsv.api.webhook.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.webhook.config.GitHubWebhookProperties
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Component
class GitHubWebhookSignatureVerifier(
    private val properties: GitHubWebhookProperties,
) {
    fun verify(
        body: ByteArray,
        signature: String,
    ) {
        val secrets = listOf(properties.secret, properties.previousSecret).filter(String::isNotBlank)
        if (secrets.isEmpty()) throw BusinessException(ErrorCode.GITHUB_WEBHOOK_NOT_CONFIGURED)
        val expected = signature.removePrefix("sha256=")
        if (!signature.startsWith("sha256=") || expected.length != 64 || expected.any { it.digitToIntOrNull(16) == null }) {
            throw BusinessException(ErrorCode.GITHUB_WEBHOOK_SIGNATURE_INVALID)
        }
        val supplied = expected.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val valid = secrets.any { secret -> MessageDigest.isEqual(sign(body, secret), supplied) }
        if (!valid) throw BusinessException(ErrorCode.GITHUB_WEBHOOK_SIGNATURE_INVALID)
    }

    private fun sign(
        body: ByteArray,
        secret: String,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(body)
    }
}
