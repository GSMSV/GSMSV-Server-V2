package com.gsmsv.api.github.domain

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GithubConnectionModelTest {
    private val userId = "user-a1b2c3d4e5f6"
    private val teamId = "team-c3d4e5f6g7h8"

    @Test
    fun `시작하면 connecting 상태의 개인 또는 팀 소유 연결이 된다`() {
        val id = IdGenerator.githubConnectionId()
        val personal = GithubConnection.start(id, Owner.User(userId), userId)

        assertTrue(id.matches(Regex("^ghc-[0-9a-hjkmnp-tv-z]{12}$")))
        assertEquals(Owner.User(userId), personal.owner)
        assertEquals(userId, personal.connectedByUserId)
        assertEquals(GithubConnectionStatus.CONNECTING, personal.status)

        val team = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.Team(teamId), userId)
        assertEquals(Owner.Team(teamId), team.owner)
    }

    @Test
    fun `콜백 검증에 성공하면 설치 정보를 채우고 connected가 된다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)

        connection.confirmConnected("123456", "octocat", GithubAccountType.USER)

        assertEquals(GithubConnectionStatus.CONNECTED, connection.status)
        assertEquals("123456", connection.installationId)
        assertEquals("octocat", connection.githubLogin)
        assertEquals(GithubAccountType.USER, connection.githubAccountType)
    }

    @Test
    fun `connecting이 아니면 확인을 다시 할 수 없다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        connection.confirmConnected("1", "octocat", GithubAccountType.USER)

        assertThrows<IllegalStateException> { connection.confirmConnected("2", "octocat", GithubAccountType.USER) }
    }

    @Test
    fun `콜백 검증 실패나 시간 초과는 failed가 된다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)

        connection.markFailed()

        assertEquals(GithubConnectionStatus.FAILED, connection.status)
        assertThrows<IllegalStateException> { connection.markFailed() }
    }

    @Test
    fun `failed·suspended·disconnected 상태만 다시 연결을 시작할 수 있다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        assertThrows<IllegalStateException> { connection.beginReconnect() }

        connection.markFailed()
        connection.beginReconnect()

        assertEquals(GithubConnectionStatus.CONNECTING, connection.status)
    }

    @Test
    fun `같은 설치로 이미 연결된 다른 연결에 흡수될 때도 connected가 된다`() {
        val existing = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)

        existing.absorb("999", "octocat", GithubAccountType.USER)

        assertEquals(GithubConnectionStatus.CONNECTED, existing.status)
        assertEquals("999", existing.installationId)
    }
}
