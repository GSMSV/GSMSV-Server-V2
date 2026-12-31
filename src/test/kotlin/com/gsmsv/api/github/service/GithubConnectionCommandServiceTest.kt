package com.gsmsv.api.github.service

import com.gsmsv.api.auth.config.AuthProperties
import com.gsmsv.api.github.client.GithubAppClient
import com.gsmsv.api.github.client.GithubAppProperties
import com.gsmsv.api.github.client.GithubInstallationAccount
import com.gsmsv.api.github.client.GithubUser
import com.gsmsv.api.github.domain.GithubAccountType
import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.domain.GithubConnectionOwnerType
import com.gsmsv.api.github.domain.GithubConnectionState
import com.gsmsv.api.github.domain.GithubConnectionStatus
import com.gsmsv.api.github.repository.GithubConnectionRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GithubConnectionCommandServiceTest {
    private val repository = mockk<GithubConnectionRepository>(relaxed = true)
    private val stateService = mockk<GithubConnectionStateService>()
    private val githubAppClient = mockk<GithubAppClient>()
    private val teamMembershipReader = mockk<TeamMembershipReader>()
    private val authProperties = AuthProperties("https://console.test")
    private val githubAppProperties =
        GithubAppProperties("app-1", "gsmsv-test", "fake-key", "oauth-client", "oauth-secret")
    private val service =
        GithubConnectionCommandService(repository, stateService, githubAppClient, teamMembershipReader, authProperties, githubAppProperties)
    private val userId = "user-a1b2c3d4e5f6"
    private val teamId = "team-c3d4e5f6g7h8"

    @Test
    fun `개인 연결 시작은 자리표시를 저장하고 state로 설치 화면 주소를 만든다`() {
        every { repository.save(any<GithubConnection>()) } answers { firstArg() }
        every { stateService.issue(any(), "/settings") } returns "state-value"

        val response = service.start(UserActor(userId), Owner.User(userId), "/settings")

        assertEquals(GithubConnectionStatus.CONNECTING.value, response.status)
        assertTrue(response.authorizeUrl.startsWith("https://github.com/apps/gsmsv-test/installations/new?state="))
        assertTrue(response.authorizeUrl.contains("state-value"))
    }

    @Test
    fun `다시 연결은 connecting으로 되돌리고 state를 새로 발급한다`() {
        val connection = failedConnection()
        every { stateService.issue(connection.id, null) } returns "state-value"

        val response = service.reconnect(connection, null)

        assertEquals(GithubConnectionStatus.CONNECTING, connection.status)
        assertEquals(connection.id, response.id)
    }

    @Test
    fun `이미 연결됐거나 연결 중이면 다시 연결에 409 충돌을 돌려준다`() {
        val connecting = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        val connected = connectedPersonal()

        for (connection in listOf(connecting, connected)) {
            val error = assertThrows<BusinessException> { service.reconnect(connection, null) }
            assertEquals(ErrorCode.CONFLICT, error.errorCode)
            assertEquals(HttpStatus.CONFLICT, error.errorCode.status)
        }
        verify(exactly = 0) { stateService.issue(any(), any()) }
    }

    @Test
    fun `연결 끊기는 저장소에서 지운다`() {
        val connection = connectedPersonal()

        service.disconnect(connection)

        verify { repository.delete(connection) }
    }

    @Test
    fun `콜백 성공은 연결을 connected로 바꾸고 connection_id를 담은 주소로 보낸다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { stateService.consume("s1") } returns GithubConnectionState(connection.id, "/settings")
        every { repository.findById(connection.id) } returns Optional.of(connection)
        every { githubAppClient.exchangeUserCode("code-1") } returns GithubUser("octocat", "user-token")
        every { githubAppClient.getInstallationAccount("999") } returns GithubInstallationAccount("octocat", GithubAccountType.USER)
        every {
            repository.findFirstByOwnerTypeAndOwnerIdAndInstallationIdAndIdNot(GithubConnectionOwnerType.USER, userId, "999", connection.id)
        } returns null

        val location = service.handleCallback("code-1", "999", "install", "s1")

        assertEquals(GithubConnectionStatus.CONNECTED, connection.status)
        assertEquals("https://console.test/settings?github=connected&connection_id=${connection.id}", location)
    }

    @Test
    fun `state가 없거나 유효하지 않으면 기본 경로로 실패 리다이렉트한다`() {
        every { stateService.consume("bad") } throws BusinessException(ErrorCode.OAUTH_STATE_INVALID)

        val location = service.handleCallback("code-1", "999", "install", "bad")

        assertEquals("https://console.test/?github=failed&error=OAUTH_STATE_INVALID", location)
    }

    @Test
    fun `설치 계정이 사람과 다르면 연결을 failed로 바꾸고 계정 불일치로 보낸다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { stateService.consume("s1") } returns GithubConnectionState(connection.id, "/settings")
        every { repository.findById(connection.id) } returns Optional.of(connection)
        every { githubAppClient.exchangeUserCode("code-1") } returns GithubUser("octocat", "user-token")
        every { githubAppClient.getInstallationAccount("999") } returns GithubInstallationAccount("other-login", GithubAccountType.USER)

        val location = service.handleCallback("code-1", "999", "install", "s1")

        assertEquals(GithubConnectionStatus.FAILED, connection.status)
        assertEquals("https://console.test/settings?github=failed&error=GITHUB_ACCOUNT_MISMATCH", location)
    }

    @Test
    fun `조직 계정은 조직 관리자 확인으로 일치 여부를 판단한다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { stateService.consume("s1") } returns GithubConnectionState(connection.id, "/settings")
        every { repository.findById(connection.id) } returns Optional.of(connection)
        val user = GithubUser("octocat", "user-token")
        every { githubAppClient.exchangeUserCode("code-1") } returns user
        every { githubAppClient.getInstallationAccount("999") } returns GithubInstallationAccount("my-org", GithubAccountType.ORGANIZATION)
        every { githubAppClient.isOrganizationAdmin("my-org", user) } returns false

        val location = service.handleCallback("code-1", "999", "install", "s1")

        assertEquals(GithubConnectionStatus.FAILED, connection.status)
        assertEquals("https://console.test/settings?github=failed&error=GITHUB_ACCOUNT_MISMATCH", location)
    }

    @Test
    fun `팀 연결은 콜백 시점에도 팀장·DevOps가 아니면 거절하고 failed로 바꾼다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.Team(teamId), userId)
        every { stateService.consume("s1") } returns GithubConnectionState(connection.id, "/settings")
        every { repository.findById(connection.id) } returns Optional.of(connection)
        every { githubAppClient.exchangeUserCode("code-1") } returns GithubUser("octocat", "user-token")
        every { githubAppClient.getInstallationAccount("999") } returns GithubInstallationAccount("octocat", GithubAccountType.USER)
        every { teamMembershipReader.findRole(teamId, userId) } returns TeamRole.MEMBER

        val location = service.handleCallback("code-1", "999", "install", "s1")

        assertEquals(GithubConnectionStatus.FAILED, connection.status)
        assertEquals("https://console.test/settings?github=failed&error=ACCESS_DENIED", location)
    }

    @Test
    fun `같은 소유자가 같은 설치로 이미 연결돼 있으면 그 연결로 흡수하고 자리표시는 지운다`() {
        val placeholder = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        val existing = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { stateService.consume("s1") } returns GithubConnectionState(placeholder.id, "/settings")
        every { repository.findById(placeholder.id) } returns Optional.of(placeholder)
        every { githubAppClient.exchangeUserCode("code-1") } returns GithubUser("octocat", "user-token")
        every { githubAppClient.getInstallationAccount("999") } returns GithubInstallationAccount("octocat", GithubAccountType.USER)
        every {
            repository.findFirstByOwnerTypeAndOwnerIdAndInstallationIdAndIdNot(
                GithubConnectionOwnerType.USER,
                userId,
                "999",
                placeholder.id,
            )
        } returns existing

        val location = service.handleCallback("code-1", "999", "install", "s1")

        assertEquals(GithubConnectionStatus.CONNECTED, existing.status)
        verify { repository.delete(placeholder) }
        assertEquals("https://console.test/settings?github=connected&connection_id=${existing.id}", location)
    }

    @Test
    fun `code나 설치 번호가 없으면 OAUTH_EXCHANGE_FAILED로 보내고 failed로 바꾼다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { stateService.consume("s1") } returns GithubConnectionState(connection.id, "/settings")
        every { repository.findById(connection.id) } returns Optional.of(connection)

        val location = service.handleCallback(null, "999", "install", "s1")

        assertEquals(GithubConnectionStatus.FAILED, connection.status)
        assertEquals("https://console.test/settings?github=failed&error=OAUTH_EXCHANGE_FAILED", location)
    }

    private fun connectedPersonal(): GithubConnection {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        connection.confirmConnected("999", "octocat", GithubAccountType.USER)
        return connection
    }

    private fun failedConnection(): GithubConnection {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        connection.markFailed()
        return connection
    }
}
