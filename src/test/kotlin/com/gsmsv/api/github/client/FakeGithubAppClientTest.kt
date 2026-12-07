package com.gsmsv.api.github.client

import com.gsmsv.api.github.domain.GithubAccountType
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeGithubAppClientTest {
    private val client = FakeGithubAppClient()

    @Test
    fun `등록하지 않은 코드·설치는 실패로 처리한다`() {
        assertEquals(ErrorCode.OAUTH_EXCHANGE_FAILED, assertFailsWith<BusinessException> { client.exchangeUserCode("x") }.errorCode)
        assertEquals(ErrorCode.GITHUB_ACCOUNT_MISMATCH, assertFailsWith<BusinessException> { client.getInstallationAccount("1") }.errorCode)
    }

    @Test
    fun `등록한 값을 그대로 돌려준다`() {
        client.registerUser("code-1", GithubUser("octocat", "token-1"))
        client.registerInstallation("999", GithubInstallationAccount("octocat", GithubAccountType.USER))
        client.registerOrganizationAdmin("my-org", "octocat")

        val user = client.exchangeUserCode("code-1")
        assertEquals("octocat", user.login)
        assertEquals(GithubInstallationAccount("octocat", GithubAccountType.USER), client.getInstallationAccount("999"))
        assertTrue(client.isOrganizationAdmin("my-org", user))
        assertFalse(client.isOrganizationAdmin("other-org", user))
    }

    @Test
    fun `저장소·브랜치 목록은 등록한 순서로 페이지를 나눈다`() {
        client.registerRepositories("999", listOf(GithubRepositoryInfo("a/1", false, "main"), GithubRepositoryInfo("a/2", false, "main")))

        val first = client.listRepositories("999", null, 1)
        assertEquals("a/1", first.items.single().fullName)
        assertEquals("1", first.nextCursor)

        val second = client.listRepositories("999", first.nextCursor, 1)
        assertEquals("a/2", second.items.single().fullName)
        assertNull(second.nextCursor)
    }

    @Test
    fun `저장소 재확인은 등록한 저장소만 찾고 나머지는 404다`() {
        client.registerRepositories("999", listOf(GithubRepositoryInfo("a/1", false, "main")))

        assertEquals(GithubRepositoryInfo("a/1", false, "main"), client.verifyRepository("999", "a/1"))
        assertEquals(
            ErrorCode.RESOURCE_NOT_FOUND,
            assertFailsWith<BusinessException> { client.verifyRepository("999", "a/2") }.errorCode,
        )
    }

    @Test
    fun `failWith를 지정하면 모든 호출이 그 오류로 실패한다`() {
        client.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE))

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, assertFailsWith<BusinessException> { client.exchangeUserCode("x") }.errorCode)

        client.failWith(null)
        client.registerUser("x", GithubUser("octocat", "t"))
        assertEquals("octocat", client.exchangeUserCode("x").login)
    }

    @Test
    fun `reset은 등록한 값과 실패 설정을 모두 지운다`() {
        client.registerUser("code-1", GithubUser("octocat", "token-1"))
        client.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE))

        client.reset()

        assertEquals(ErrorCode.OAUTH_EXCHANGE_FAILED, assertFailsWith<BusinessException> { client.exchangeUserCode("code-1") }.errorCode)
    }
}
