package com.gsmsv.api.global.grn

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// 맞는/틀린 목록은 Contracts-V2 `constants/resource-id.md` 3·6장의 예시를 옮겨 왔다
class IdParserTest {
    @Test
    fun `맞는 사용자·팀 id는 그대로 돌려준다`() {
        assertEquals("user-8hq2m5v7c3kx", IdParser.requireUserId("user-8hq2m5v7c3kx"))
        assertEquals("team-4p8w2k9m1xza", IdParser.requireTeamId("team-4p8w2k9m1xza"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "user-8hq2m5v7c3k",
            "user-8hq2m5v7c3kxa",
            "user-8hq2m5v7c3kl",
            "USER-8hq2m5v7c3kx",
            "user_8hq2m5v7c3kx",
            "8hq2m5v7c3kx",
            "team-4p8w2k9m1xza",
            " user-8hq2m5v7c3kx",
            "user-8hq2m5v7c3kx\n",
        ],
    )
    fun `틀린 사용자 id는 INVALID_RESOURCE_ID로 거절한다`(id: String) {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, assertThrows<BusinessException> { IdParser.requireUserId(id) }.errorCode)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "team-4p8w2k9m1xz", "team-4p8w2k9m1xzo", "user-8hq2m5v7c3kx", "grn:team-4p8w2k9m1xza"])
    fun `틀린 팀 id는 INVALID_RESOURCE_ID로 거절한다`(id: String) {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, assertThrows<BusinessException> { IdParser.requireTeamId(id) }.errorCode)
    }

    @Test
    fun `서비스 자원 id 형식이면 true다`() {
        assertTrue(IdParser.isServiceResourceId("vm-k3m9x2p7q4ta", ResourceType.VM))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "VM-k3m9x2p7q4ta",
            "vm-k3m9x2p7q4tl",
            "vm-k3m9x2p7",
            "k3m9x2p7q4ta",
            "vm_k3m9x2p7q4ta",
            "snap-7qz3m8k2",
            "db-k3m9x2p7q4ta",
            "vm-k3m9x2p7q4ta\n",
            "ubuntu-template",
        ],
    )
    fun `서비스 자원 id 형식이 아니거나 종류가 다르면 false다`(id: String) {
        assertFalse(IdParser.isServiceResourceId(id, ResourceType.VM))
    }

    @Test
    fun `맞는 알림 id는 그대로 돌려준다`() {
        assertEquals("ntf-4k8m2q9t", IdParser.requireNotificationId("ntf-4k8m2q9t"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "ntf-4k8m2q9", "ntf-4k8m2q9tx", "ntf-4k8m2q9l", "NTF-4k8m2q9t", "snap-7qz3m8k2", "ntf-4k8m2q9t\n"])
    fun `틀린 알림 id는 INVALID_RESOURCE_ID로 거절한다`(id: String) {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, assertThrows<BusinessException> { IdParser.requireNotificationId(id) }.errorCode)
    }

    @Test
    fun `맞는 operation id는 그대로 돌려준다`() {
        assertEquals("op-7w8k9q0p1a2s", IdParser.requireOperationId("op-7w8k9q0p1a2s"))
    }

    @Test
    fun `새로 만든 operation id는 형식 검사를 통과한다`() {
        repeat(100) {
            val id = IdGenerator.operationId()
            assertEquals(id, IdParser.requireOperationId(id))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["", "op-7w8k9q0p1a2", "op-7w8k9q0p1a2sx", "op-7w8k9q0p1a2l", "OP-7w8k9q0p1a2s", "job-7w8k9q0p1a2s", "op-7w8k9q0p1a2s\n"],
    )
    fun `틀린 operation id는 INVALID_RESOURCE_ID로 거절한다`(id: String) {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, assertThrows<BusinessException> { IdParser.requireOperationId(id) }.errorCode)
    }

    @Test
    fun `맞는 GitHub 연결 id는 그대로 돌려준다`() {
        assertEquals("ghc-4p8w2k9m1xza", IdParser.requireGithubConnectionId("ghc-4p8w2k9m1xza"))
    }

    @Test
    fun `새로 만든 GitHub 연결 id는 형식 검사를 통과한다`() {
        repeat(100) {
            val id = IdGenerator.githubConnectionId()
            assertEquals(id, IdParser.requireGithubConnectionId(id))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["", "ghc-4p8w2k9m1xz", "ghc-4p8w2k9m1xzax", "ghc-4p8w2k9m1xzl", "GHC-4p8w2k9m1xza", "team-4p8w2k9m1xza"],
    )
    fun `틀린 GitHub 연결 id는 INVALID_RESOURCE_ID로 거절한다`(id: String) {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, assertThrows<BusinessException> { IdParser.requireGithubConnectionId(id) }.errorCode)
    }

    @Test
    fun `맞는 하위 자원 id는 접두사 10종 모두 종류와 함께 돌려준다`() {
        val examples =
            mapOf(
                SubResourceType.SNAPSHOT to "snap-7qz3m8k2",
                SubResourceType.PORT_FORWARD to "port-5q8w3n7z",
                SubResourceType.DOMAIN to "domain-4k8m2q9t",
                SubResourceType.FIREWALL_RULE to "fwrule-7m3k9p2x",
                SubResourceType.TRIGGER to "trigger-5n3w7r2x",
                SubResourceType.VERSION to "version-9c4m6k2p",
                SubResourceType.BACKUP to "backup-3x7q9m4k",
                SubResourceType.SERVICE to "service-6t2p8w4z",
                SubResourceType.ENVIRONMENT to "env-2k9m5x7q",
                SubResourceType.DEPLOYMENT to "deployment-8q4n6c3v",
            )

        assertEquals(SubResourceType.entries.toSet(), examples.keys)
        for ((type, id) in examples) {
            assertEquals(SubResourceId(type, id), IdParser.parseSubResourceId(id))
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "snap-7qz3m8k",
            "snap-7qz3m8k2a",
            "snap-7qz3m8ki",
            "SNAP-7qz3m8k2",
            "snap_7qz3m8k2",
            "7qz3m8k2",
            "vm-7qz3m8k2",
            "unknown-7qz3m8k2",
            "snap-7qz3m8k2/port-5q8w3n7z",
        ],
    )
    fun `틀린 하위 자원 id는 INVALID_RESOURCE_ID로 거절한다`(id: String) {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, assertThrows<BusinessException> { IdParser.parseSubResourceId(id) }.errorCode)
    }

    @Test
    fun `하위 자원 id 종류가 기대와 다르면 GRN_RESOURCE_TYPE_MISMATCH로 거절한다`() {
        val exception = assertThrows<BusinessException> { IdParser.parseSubResourceId("port-5q8w3n7z", SubResourceType.SNAPSHOT) }

        assertEquals(ErrorCode.GRN_RESOURCE_TYPE_MISMATCH, exception.errorCode)
    }

    @Test
    fun `접두사는 서비스 자원·하위 자원·사용자·팀을 통틀어 서로 다르다`() {
        val prefixes =
            ResourceType.entries.map { it.prefix } + SubResourceType.entries.map { it.prefix } + listOf("user", "team")

        assertEquals(prefixes.size, prefixes.toSet().size)
    }
}
