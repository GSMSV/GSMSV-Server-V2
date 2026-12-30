package com.gsmsv.api.user.client

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.user.config.OAuthClientRegistration
import com.gsmsv.api.user.config.OAuthConnectionProperties
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OAuthProviderClientTest {
    private val properties =
        OAuthConnectionProperties(
            github = OAuthClientRegistration("github-client", "github-secret", "https://api.test/github/callback"),
            discord = OAuthClientRegistration("discord-client", "discord-secret", "https://api.test/discord/callback"),
        )

    @Test
    fun `GitHub 인가에는 scope를 요청하지 않고 사용자 번호와 이름을 조회한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GitHubOAuthClient(properties, builder.build())

        val authorizationUri = client.authorizationUri("one-time-state")
        assertTrue(authorizationUri.contains("state=one-time-state"))
        assertFalse(authorizationUri.contains("scope="))

        server
            .expect(requestTo("https://github.com/login/oauth/access_token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("client_secret=github-secret")))
            .andRespond(withSuccess("""{"access_token":"temporary-token"}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://api.github.com/user"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer temporary-token"))
            .andRespond(withSuccess("""{"id":1234,"login":"octocat","name":"Octo Name"}""", MediaType.APPLICATION_JSON))

        assertEquals(ExternalIdentity("1234", "Octo Name"), client.fetchIdentity("authorization-code"))
        server.verify()
    }

    @Test
    fun `Discord 인가는 identify만 요청하고 global name을 사용한다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = DiscordOAuthClient(properties, builder.build())

        val authorizationUri = client.authorizationUri("one-time-state")
        assertTrue(authorizationUri.contains("scope=identify"))
        assertTrue(authorizationUri.contains("response_type=code"))

        server
            .expect(requestTo("https://discord.com/api/oauth2/token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("client_secret=discord-secret")))
            .andRespond(withSuccess("""{"access_token":"temporary-token"}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://discord.com/api/users/@me"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer temporary-token"))
            .andRespond(withSuccess("""{"id":"5678","username":"discord-user","global_name":"Discord Name"}""", MediaType.APPLICATION_JSON))

        assertEquals(ExternalIdentity("5678", "Discord Name"), client.fetchIdentity("authorization-code"))
        server.verify()
    }

    @Test
    fun `OAuth provider가 코드를 거부하면 교환 오류만 돌려준다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = GitHubOAuthClient(properties, builder.build())
        server
            .expect(requestTo("https://github.com/login/oauth/access_token"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("""{"error":"invalid_grant"}"""))

        assertEquals(
            ErrorCode.OAUTH_EXCHANGE_FAILED,
            assertFailsWith<BusinessException> { client.fetchIdentity("invalid-code") }.errorCode,
        )
        server.verify()
    }

    @Test
    fun `Discord 사용자 번호가 숫자가 아니면 연결하지 않는다`() {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = DiscordOAuthClient(properties, builder.build())
        server
            .expect(requestTo("https://discord.com/api/oauth2/token"))
            .andRespond(withSuccess("""{"access_token":"temporary-token"}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://discord.com/api/users/@me"))
            .andRespond(
                withSuccess(
                    """{"id":"not-numeric","username":"discord-user","global_name":"Discord Name"}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(
            ErrorCode.OAUTH_EXCHANGE_FAILED,
            assertFailsWith<BusinessException> { client.fetchIdentity("authorization-code") }.errorCode,
        )
        server.verify()
    }
}
