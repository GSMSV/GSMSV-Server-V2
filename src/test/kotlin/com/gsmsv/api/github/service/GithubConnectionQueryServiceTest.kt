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
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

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
    fun `서비스 생성용 재확인은 설치 id로 저장소를 다시 확인한다`() {
        val connection = connected("ghc-eeeeeeeeeeee", Instant.now())
        every { repository.findById(connection.id) } returns Optional.of(connection)
        every { githubAppClient.verifyRepository("123456", "example/repo") } returns GithubRepositoryInfo("example/repo", false, "main")

        val info = query.verifyForService(connection.id, Owner.User(userId), "example/repo")

        assertEquals("example/repo", info.fullName)
    }

    @Test
    fun `서비스 생성용 재확인은 연결이 없거나 소유자가 다르면 404다`() {
        every { repository.findById("ghc-ffffffffffff") } returns Optional.empty()
        val notFound = assertThrows<BusinessException> { query.verifyForService("ghc-ffffffffffff", Owner.User(userId), "example/repo") }
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, notFound.errorCode)

        val connection = connected("ghc-gggggggggggg", Instant.now())
        every { repository.findById(connection.id) } returns Optional.of(connection)
        val otherOwner =
            assertThrows<BusinessException> { query.verifyForService(connection.id, Owner.User("user-z9z9z9z9z9z9"), "example/repo") }
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, otherOwner.errorCode)
    }

    @Test
    fun `서비스 생성용 재확인은 connected가 아니면 409다`() {
        val connecting = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { repository.findById(connecting.id) } returns Optional.of(connecting)

        val e = assertThrows<BusinessException> { query.verifyForService(connecting.id, Owner.User(userId), "example/repo") }

        assertEquals(ErrorCode.GITHUB_CONNECTION_NOT_READY, e.errorCode)
        assertEquals(mapOf("connection_id" to connecting.id, "status" to "connecting"), e.details)
    }

    @Test
    fun `connected가 아닌 연결의 저장소·브랜치 목록은 409다`() {
        val connecting = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)

        val e1 = assertThrows<BusinessException> { query.listRepositories(connecting, CursorPageRequest()) }
        val e2 = assertThrows<BusinessException> { query.listBranches(connecting, "example/repo", CursorPageRequest()) }

        assertEquals(ErrorCode.GITHUB_CONNECTION_NOT_READY, e1.errorCode)
        assertEquals(ErrorCode.GITHUB_CONNECTION_NOT_READY, e2.errorCode)
    }

    @Test
    fun `브랜치 목록은 저장소와 설치 id로 GitHub API를 조회해 응답으로 바꾼다`() {
        val connection = connected("ghc-dddddddddddd", Instant.now())
        every { githubAppClient.listBranches("123456", "example/repo", null, 20) } returns
            GithubPage(listOf(GithubBranchInfo("main", true), GithubBranchInfo("dev", false)), null)

        val page = query.listBranches(connection, "example/repo", CursorPageRequest())

        assertEquals(listOf("main" to true, "dev" to false), page.items.map { it.name to it.default })
    }

    @Test
    fun `배포용 브랜치 최신 커밋과 커밋 확인은 설치 id로 GitHub API를 조회한다`() {
        val connection = connected("ghc-hhhhhhhhhhhh", Instant.now())
        every { repository.findById(connection.id) } returns Optional.of(connection)
        every { githubAppClient.findBranchHead("123456", "example/repo", "main") } returns "a".repeat(40)
        every { githubAppClient.isCommitOnBranch("123456", "example/repo", "main", "b".repeat(40)) } returns true

        assertEquals("a".repeat(40), query.findBranchHead(connection.id, Owner.User(userId), "example/repo", "main"))
        assertEquals(true, query.isCommitOnBranch(connection.id, Owner.User(userId), "example/repo", "main", "b".repeat(40)))
    }

    @Test
    fun `배포용 조회도 소유자가 다르면 404, connected가 아니면 409다`() {
        val connection = connected("ghc-jjjjjjjjjjjj", Instant.now())
        every { repository.findById(connection.id) } returns Optional.of(connection)
        val otherOwner =
            assertThrows<BusinessException> {
                query.findBranchHead(connection.id, Owner.User("user-z9z9z9z9z9z9"), "example/repo", "main")
            }
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, otherOwner.errorCode)

        val connecting = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User(userId), userId)
        every { repository.findById(connecting.id) } returns Optional.of(connecting)
        val notConnected =
            assertThrows<BusinessException> {
                query.isCommitOnBranch(connecting.id, Owner.User(userId), "example/repo", "main", "b".repeat(40))
            }
        assertEquals(ErrorCode.GITHUB_CONNECTION_NOT_READY, notConnected.errorCode)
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
