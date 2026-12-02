package com.gsmsv.api.github.service

import com.gsmsv.api.github.client.GithubAppClient
import com.gsmsv.api.github.client.GithubBranchInfo
import com.gsmsv.api.github.client.GithubPage
import com.gsmsv.api.github.client.GithubRepositoryInfo
import com.gsmsv.api.github.domain.GithubAccountType
import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.domain.GithubConnectionOwnerType
import com.gsmsv.api.github.repository.GithubConnectionRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.user.dto.UserSummary
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GithubConnectionQueryServiceTest {
    private val repository = mockk<GithubConnectionRepository>()
    private val githubAppClient = mockk<GithubAppClient>()
    private val userService = mockk<UserService>()
    private val query = GithubConnectionQueryService(repository, githubAppClient, userService)
    private val userId = "user-a1b2c3d4e5f6"

    @Test
    fun `연결 목록은 연결한 오래된 순으로 커서 페이지를 나눈다`() {
        val oldest = connected("ghc-aaaaaaaaaaaa", Instant.parse("2026-11-01T00:00:00Z"))
        val newest = connected("ghc-bbbbbbbbbbbb", Instant.parse("2026-11-02T00:00:00Z"))
        every { repository.findAllByOwnerTypeAndOwnerId(GithubConnectionOwnerType.USER, userId) } returns listOf(newest, oldest)
        every { userService.findSummariesByIds(any()) } returns mapOf(userId to UserSummary(userId, "홍길동", "a@example.com"))

        val page = query.list(Owner.User(userId), CursorPageRequest(limit = 1))

        assertEquals(listOf(oldest.id), page.items.map { it.id })
        assertEquals("홍길동", page.items.single().connectedBy)
        assertNotNull(page.nextCursor)
    }

    @Test
    fun `저장소 목록은 설치 id로 GitHub API를 조회해 응답으로 바꾼다`() {
        val connection = connected("ghc-cccccccccccc", Instant.now())
        every { githubAppClient.listRepositories("123456", null, 20) } returns
            GithubPage(listOf(GithubRepositoryInfo("example/repo", true, "main")), "next")

        val page = query.listRepositories(connection, CursorPageRequest())

        assertEquals("example/repo", page.items.single().fullName)
        assertEquals(true, page.items.single().isPrivate)
        assertEquals("next", page.nextCursor)
    }

    @Test
    fun `connected가 아닌 연결의 저장소·브랜치 목록은 409다`() {
        val connecting = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)

        val e1 = assertThrows<BusinessException> { query.listRepositories(connecting, CursorPageRequest()) }
        val e2 = assertThrows<BusinessException> { query.listBranches(connecting, "example/repo", CursorPageRequest()) }

        assertEquals(ErrorCode.CONFLICT, e1.errorCode)
        assertEquals(ErrorCode.CONFLICT, e2.errorCode)
    }

    @Test
    fun `브랜치 목록은 저장소와 설치 id로 GitHub API를 조회해 응답으로 바꾼다`() {
        val connection = connected("ghc-dddddddddddd", Instant.now())
        every { githubAppClient.listBranches("123456", "example/repo", null, 20) } returns
            GithubPage(listOf(GithubBranchInfo("main", true), GithubBranchInfo("dev", false)), null)

        val page = query.listBranches(connection, "example/repo", CursorPageRequest())

        assertEquals(listOf("main" to true, "dev" to false), page.items.map { it.name to it.default })
    }

    private fun connected(
        id: String,
        createdAt: Instant,
    ): GithubConnection {
        val connection = GithubConnection(id, Owner.User(userId), userId, createdAt)
        connection.confirmConnected("123456", "octocat", GithubAccountType.USER)
        return connection
    }
}
