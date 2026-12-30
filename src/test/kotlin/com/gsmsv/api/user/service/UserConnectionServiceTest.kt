package com.gsmsv.api.user.service

import com.gsmsv.api.auth.config.AuthProperties
import com.gsmsv.api.auth.service.LoginStateService
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.user.client.ExternalIdentity
import com.gsmsv.api.user.client.OAuthProviderClient
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.repository.UserConnectionRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserConnectionServiceTest {
    private val stateService = mockk<LoginStateService>()
    private val repository = mockk<UserConnectionRepository>()
    private val writer = mockk<UserConnectionWriter>(relaxed = true)
    private val github = mockk<OAuthProviderClient>()
    private val discord = mockk<OAuthProviderClient>()
    private val service =
        UserConnectionService(listOf(github, discord), stateService, repository, writer, AuthProperties("https://console.test"), mockk())

    init {
        every { github.provider } returns ConnectionProvider.GITHUB
        every { discord.provider } returns ConnectionProvider.DISCORD
    }

    @Test
    fun `연결 시작은 요청 사용자와 provider를 묶은 state로 인가 URI를 만든다`() {
        every { github.authorizationUri("opaque-state") } returns "https://github.test/?state=opaque-state"
        every { stateService.issueConnectionState(USER_ID, "GITHUB", any()) } answers {
            thirdArg<(String) -> String>()("opaque-state")
        }

        val uri = service.startAuthorization(USER_ID, ConnectionProvider.GITHUB)

        assertEquals("https://github.test/?state=opaque-state", uri)
    }

    @Test
    fun `유효한 callback은 state 사용자를 연결하고 고정된 설정 경로로 돌려보낸다`() {
        every { stateService.consumeConnectionState("opaque-state", "GITHUB") } returns USER_ID
        every { github.fetchIdentity("code-value") } returns ExternalIdentity("123", "표시 이름")

        val location = service.handleCallback(ConnectionProvider.GITHUB, "code-value", "opaque-state", null)

        assertEquals("https://console.test/settings/account/connections?github=connected", location)
        verify { writer.link(USER_ID, ConnectionProvider.GITHUB, ExternalIdentity("123", "표시 이름")) }
    }

    @Test
    fun `state 검증 실패는 오류 코드만 포함한 고정 경로로 돌려보낸다`() {
        every { stateService.consumeConnectionState("bad-state", "DISCORD") } throws BusinessException(ErrorCode.OAUTH_STATE_INVALID)

        val location = service.handleCallback(ConnectionProvider.DISCORD, "attacker-code", "bad-state", null)

        assertEquals("https://console.test/settings/account/connections?error=OAUTH_STATE_INVALID", location)
        assertFalse(location.contains("attacker-code"))
        verify(exactly = 0) { writer.link(any(), any(), any()) }
    }

    @Test
    fun `provider 취소 오류는 provider 메시지를 반영하지 않는다`() {
        every { stateService.consumeConnectionState("opaque-state", "DISCORD") } returns USER_ID

        val location = service.handleCallback(ConnectionProvider.DISCORD, null, "opaque-state", "provider-secret-value")

        assertTrue(location.endsWith("?error=OAUTH_EXCHANGE_FAILED"))
        assertFalse(location.contains("provider-secret-value"))
        verify(exactly = 0) { writer.link(any(), any(), any()) }
    }

    @Test
    fun `연결 상태는 현재 사용자와 provider로 조회한다`() {
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.DISCORD) } returns true

        assertTrue(service.isConnected(USER_ID, ConnectionProvider.DISCORD))
    }

    @Test
    fun `현재 연결 목록을 provider별로 반환한다`() {
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.GITHUB) } returns true
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.DISCORD) } returns false

        assertEquals(Connections(github = true, discord = false), service.findConnections(USER_ID))
    }

    private companion object {
        const val USER_ID = "user-0123456789ab"
    }
}
