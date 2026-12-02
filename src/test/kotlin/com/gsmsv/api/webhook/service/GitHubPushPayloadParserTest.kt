package com.gsmsv.api.webhook.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GitHubPushPayloadParserTest {
    private val parser = GitHubPushPayloadParser(JsonMapper.builder().build())

    @Test
    fun `push payload에서 저장소 ref 삭제 여부와 sender id를 읽는다`() {
        val payload = parser.parse(VALID_PUSH.toByteArray())

        assertEquals(GitHubPushPayload("owner/repo", "refs/heads/main", false, "987654", false), payload)
    }

    @Test
    fun `필수 push 필드가 없으면 검증 오류를 돌려준다`() {
        val invalid = """{"ref":"refs/heads/main"}""".toByteArray()

        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertFailsWith<BusinessException> { parser.parse(invalid) }.errorCode,
        )
    }

    private companion object {
        const val VALID_PUSH =
            """{"after":"1111111111111111111111111111111111111111","before":"0000000000000000000000000000000000000000","created":false,"deleted":false,"forced":false,"ref":"refs/heads/main","repository":{"id":123456,"full_name":"owner/repo"},"installation":{"id":654321},"sender":{"id":987654,"login":"contributor"}}"""
    }
}
