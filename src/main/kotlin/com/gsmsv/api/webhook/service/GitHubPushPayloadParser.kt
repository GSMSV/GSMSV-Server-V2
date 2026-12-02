package com.gsmsv.api.webhook.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

data class GitHubPushPayload(
    val repository: String,
    val ref: String,
    val deleted: Boolean,
    val senderId: String?,
    val ghostSender: Boolean,
)

@Component
class GitHubPushPayloadParser(
    private val objectMapper: JsonMapper,
) {
    fun parse(body: ByteArray): GitHubPushPayload {
        val root =
            try {
                objectMapper.readTree(body)
            } catch (_: JacksonException) {
                throw BusinessException(ErrorCode.VALIDATION_FAILED)
            }
        if (root == null || !root.isObject) throw BusinessException(ErrorCode.VALIDATION_FAILED)

        val repository = root.path("repository")
        val installation = root.path("installation")
        val sender = root.get("sender")
        val fullName = repository.text("full_name")
        repository.long("id")
        installation.long("id")
        val ref = root.text("ref")
        root.text("before")
        root.text("after")
        root.boolean("created")
        val deleted = root.boolean("deleted")
        root.boolean("forced")
        val senderId =
            when {
                sender == null || sender.isNull -> {
                    null
                }

                !sender.isObject -> {
                    throw BusinessException(ErrorCode.VALIDATION_FAILED)
                }

                sender.get("id") == null -> {
                    null
                }

                sender.get("id").isIntegralNumber -> {
                    sender
                        .get("id")
                        .longValue()
                        .takeIf { it > 0 }
                        ?.toString()
                        ?: throw BusinessException(ErrorCode.VALIDATION_FAILED)
                }

                else -> {
                    throw BusinessException(ErrorCode.VALIDATION_FAILED)
                }
            }
        val senderLogin =
            sender?.get("login")?.let { node ->
                if (!node.isString) throw BusinessException(ErrorCode.VALIDATION_FAILED)
                node.stringValue()
            }
        return GitHubPushPayload(fullName, ref, deleted, senderId, senderLogin == "ghost")
    }

    private fun JsonNode.text(field: String): String =
        get(field)?.takeIf(JsonNode::isString)?.stringValue()?.takeIf(String::isNotBlank)
            ?: throw BusinessException(ErrorCode.VALIDATION_FAILED)

    private fun JsonNode.long(field: String): Long =
        get(field)?.takeIf(JsonNode::isIntegralNumber)?.longValue()?.takeIf { it > 0 }
            ?: throw BusinessException(ErrorCode.VALIDATION_FAILED)

    private fun JsonNode.boolean(field: String): Boolean =
        get(field)?.takeIf(JsonNode::isBoolean)?.booleanValue()
            ?: throw BusinessException(ErrorCode.VALIDATION_FAILED)
}
