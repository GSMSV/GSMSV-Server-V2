package com.gsmsv.api.github.client

import com.gsmsv.api.github.domain.GithubAccountType
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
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
import java.security.KeyPairGenerator
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpGithubAppClientTest {
    private val properties =
        GithubAppProperties(
            appId = "app-123",
            appSlug = "gsmsv-test",
            privateKey = testPrivateKeyPem(),
            oauthClientId = "oauth-id",
            oauthClientSecret = "oauth-secret",
        )
    private val apiBuilder = RestClient.builder().baseUrl("http://api.test")
    private val oauthBuilder = RestClient.builder().baseUrl("http://oauth.test")
    private val apiServer = MockRestServiceServer.bindTo(apiBuilder).build()
    private val oauthServer = MockRestServiceServer.bindTo(oauthBuilder).build()
    private val client =
        HttpGithubAppClient(
            properties,
            apiBuilder.build(),
            oauthBuilder.build(),
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC),
        )

    @Test
    fun `사용자 코드를 교환해 로그인 이름을 받는다`() {
        oauthServer
            .expect(requestTo("http://oauth.test/login/oauth/access_token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string(containsString("client_id=oauth-id")))
            .andExpect(content().string(containsString("code=code-1")))
            .andRespond(withSuccess("""{"access_token":"user-token"}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/user"))
            .andExpect(header("Authorization", "Bearer user-token"))
            .andRespond(withSuccess("""{"login":"octocat"}""", MediaType.APPLICATION_JSON))

        val user = client.exchangeUserCode("code-1")

        assertEquals("octocat", user.login)
        assertEquals("user-token", user.accessToken)
    }

    @Test
    fun `사용자 코드가 거절되면 OAUTH_EXCHANGE_FAILED다`() {
        oauthServer.expect(requestTo("http://oauth.test/login/oauth/access_token")).andRespond(withStatus(HttpStatus.BAD_REQUEST))

        assertEquals(ErrorCode.OAUTH_EXCHANGE_FAILED, assertFailsWith<BusinessException> { client.exchangeUserCode("bad") }.errorCode)
    }

    @Test
    fun `GitHub가 5xx면 UPSTREAM_UNAVAILABLE이다`() {
        oauthServer.expect(requestTo("http://oauth.test/login/oauth/access_token")).andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, assertFailsWith<BusinessException> { client.exchangeUserCode("x") }.errorCode)
    }

    @Test
    fun `설치 계정을 앱 JWT로 조회한다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999"))
            .andExpect(header("Authorization", startsWith("Bearer ey")))
            .andRespond(withSuccess("""{"account":{"login":"my-org","type":"Organization"}}""", MediaType.APPLICATION_JSON))

        val account = client.getInstallationAccount("999")

        assertEquals("my-org", account.login)
        assertEquals(GithubAccountType.ORGANIZATION, account.type)
    }

    @Test
    fun `모르는 설치 번호는 계정 불일치다`() {
        apiServer.expect(requestTo("http://api.test/app/installations/999")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertEquals(
            ErrorCode.GITHUB_ACCOUNT_MISMATCH,
            assertFailsWith<BusinessException> { client.getInstallationAccount("999") }.errorCode,
        )
    }

    @Test
    fun `조직 관리자 확인은 role과 state를 모두 본다`() {
        apiServer
            .expect(requestTo("http://api.test/orgs/my-org/memberships/octocat"))
            .andExpect(header("Authorization", "Bearer user-token"))
            .andRespond(withSuccess("""{"role":"admin","state":"active"}""", MediaType.APPLICATION_JSON))

        assertTrue(client.isOrganizationAdmin("my-org", GithubUser("octocat", "user-token")))
    }

    @Test
    fun `조직 멤버가 아니면(404) 관리자가 아니다`() {
        apiServer.expect(requestTo("http://api.test/orgs/my-org/memberships/octocat")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertFalse(client.isOrganizationAdmin("my-org", GithubUser("octocat", "user-token")))
    }

    @Test
    fun `저장소 목록은 설치 토큰을 받아 조회하고 Link 헤더로 다음 페이지를 안다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/installation/repositories?per_page=20&page=1"))
            .andExpect(header("Authorization", "Bearer inst-token"))
            .andRespond(
                withSuccess(
                    """{"repositories":[{"full_name":"example/repo","private":true,"default_branch":"main"}]}""",
                    MediaType.APPLICATION_JSON,
                ).headers(
                    org.springframework.http.HttpHeaders().apply {
                        add("Link", "<http://api.test/installation/repositories?page=2>; rel=\"next\"")
                    },
                ),
            )

        val page = client.listRepositories("999", null, 20)

        assertEquals("example/repo", page.items.single().fullName)
        assertEquals(true, page.items.single().private)
        assertEquals("main", page.items.single().defaultBranch)
        assertEquals(encodePage(2), page.nextCursor)
    }

    @Test
    fun `연결로 볼 수 없는 저장소 목록 조회(404)는 RESOURCE_NOT_FOUND이고 UPSTREAM_UNAVAILABLE이 아니다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/installation/repositories?per_page=20&page=1"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertEquals(
            ErrorCode.RESOURCE_NOT_FOUND,
            assertFailsWith<BusinessException> { client.listRepositories("999", null, 20) }.errorCode,
        )
    }

    @Test
    fun `연결로 볼 수 없는 저장소의 브랜치 조회(404)도 RESOURCE_NOT_FOUND다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer.expect(requestTo("http://api.test/repos/example/repo")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        val e = assertFailsWith<BusinessException> { client.listBranches("999", "example/repo", null, 20) }
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, e.errorCode)
    }

    @Test
    fun `설치 토큰은 만료 전까지 다시 요청하지 않는다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/installation/repositories?per_page=20&page=1"))
            .andRespond(withSuccess("""{"repositories":[]}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/installation/repositories?per_page=20&page=1"))
            .andRespond(withSuccess("""{"repositories":[]}""", MediaType.APPLICATION_JSON))

        client.listRepositories("999", null, 20)
        client.listRepositories("999", null, 20)

        apiServer.verify()
    }

    @Test
    fun `브랜치 목록은 저장소 기본 브랜치와 비교해 default를 정한다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/repos/example/repo"))
            .andRespond(
                withSuccess("""{"full_name":"example/repo","private":false,"default_branch":"main"}""", MediaType.APPLICATION_JSON),
            )
        apiServer
            .expect(requestTo("http://api.test/repos/example/repo/branches?per_page=20&page=1"))
            .andRespond(withSuccess("""[{"name":"main"},{"name":"dev"}]""", MediaType.APPLICATION_JSON))

        val page = client.listBranches("999", "example/repo", null, 20)

        assertEquals(listOf("main" to true, "dev" to false), page.items.map { it.name to it.default })
        assertNull(page.nextCursor)
    }

    @Test
    fun `저장소 재확인은 설치 토큰으로 조회한 저장소 정보를 돌려준다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer
            .expect(requestTo("http://api.test/repos/example/repo"))
            .andExpect(header("Authorization", "Bearer inst-token"))
            .andRespond(
                withSuccess("""{"full_name":"example/repo","private":true,"default_branch":"main"}""", MediaType.APPLICATION_JSON),
            )

        val repository = client.verifyRepository("999", "example/repo")

        assertEquals("example/repo", repository.fullName)
        assertEquals(true, repository.private)
        assertEquals("main", repository.defaultBranch)
    }

    @Test
    fun `연결로 볼 수 없는 저장소 재확인(404)은 RESOURCE_NOT_FOUND다`() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
        apiServer.expect(requestTo("http://api.test/repos/example/repo")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertEquals(
            ErrorCode.RESOURCE_NOT_FOUND,
            assertFailsWith<BusinessException> { client.verifyRepository("999", "example/repo") }.errorCode,
        )
    }

    @Test
    fun `브랜치 최신 커밋은 브랜치 이름을 인코딩해 조회한다`() {
        expectInstallationToken()
        apiServer
            .expect(requestTo("http://api.test/repos/example/repo/branches/release%2F1.0"))
            .andExpect(header("Authorization", "Bearer inst-token"))
            .andRespond(withSuccess("""{"name":"release/1.0","commit":{"sha":"$SHA"}}""", MediaType.APPLICATION_JSON))

        assertEquals(SHA, client.findBranchHead("999", "example/repo", "release/1.0"))
    }

    @Test
    fun `볼 수 없는 브랜치(404)의 최신 커밋은 null이다`() {
        expectInstallationToken()
        apiServer.expect(requestTo("http://api.test/repos/example/repo/branches/main")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(client.findBranchHead("999", "example/repo", "main"))
    }

    @Test
    fun `브랜치가 커밋보다 앞서거나 같으면 브랜치에 있는 커밋이다`() {
        expectInstallationToken()
        listOf("ahead", "identical").forEach { status ->
            apiServer
                .expect(requestTo("http://api.test/repos/example/repo/compare/$SHA...main?per_page=1"))
                .andExpect(header("Authorization", "Bearer inst-token"))
                .andRespond(withSuccess("""{"status":"$status"}""", MediaType.APPLICATION_JSON))
        }

        assertTrue(client.isCommitOnBranch("999", "example/repo", "main", SHA))
        assertTrue(client.isCommitOnBranch("999", "example/repo", "main", SHA))
    }

    @Test
    fun `브랜치가 커밋보다 뒤지거나 갈라졌으면 브랜치에 없는 커밋이다`() {
        expectInstallationToken()
        listOf("behind", "diverged").forEach { status ->
            apiServer
                .expect(requestTo("http://api.test/repos/example/repo/compare/$SHA...main?per_page=1"))
                .andRespond(withSuccess("""{"status":"$status"}""", MediaType.APPLICATION_JSON))
        }

        assertFalse(client.isCommitOnBranch("999", "example/repo", "main", SHA))
        assertFalse(client.isCommitOnBranch("999", "example/repo", "main", SHA))
    }

    @Test
    fun `저장소에 없는 커밋(404)은 브랜치에 없는 커밋이다`() {
        expectInstallationToken()
        apiServer
            .expect(requestTo("http://api.test/repos/example/repo/compare/$SHA...main?per_page=1"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertFalse(client.isCommitOnBranch("999", "example/repo", "main", SHA))
    }

    @Test
    fun `커밋 비교가 5xx면 UPSTREAM_UNAVAILABLE이다`() {
        expectInstallationToken()
        apiServer
            .expect(requestTo("http://api.test/repos/example/repo/compare/$SHA...main?per_page=1"))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        assertEquals(
            ErrorCode.UPSTREAM_UNAVAILABLE,
            assertFailsWith<BusinessException> { client.isCommitOnBranch("999", "example/repo", "main", SHA) }.errorCode,
        )
    }

    private fun expectInstallationToken() {
        apiServer
            .expect(requestTo("http://api.test/app/installations/999/access_tokens"))
            .andRespond(withSuccess("""{"token":"inst-token","expires_at":"2026-01-01T01:00:00Z"}""", MediaType.APPLICATION_JSON))
    }

    private fun encodePage(page: Int): String = Base64.getUrlEncoder().withoutPadding().encodeToString(page.toString().toByteArray())

    private companion object {
        const val SHA = "3f2a9c1e7b4d6a8f0e2c4b6d8a0f1e3c5b7d9a1f"

        fun testPrivateKeyPem(): String {
            val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keyPair.private.encoded)
            return "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----"
        }
    }
}
