package com.gsmsv.api.github.controller

import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.dto.GithubAccountResponse
import com.gsmsv.api.github.dto.GithubBranchResponse
import com.gsmsv.api.github.dto.GithubConnectionStartResponse
import com.gsmsv.api.github.dto.GithubConnectionSummaryResponse
import com.gsmsv.api.github.dto.GithubRepositoryResponse
import com.gsmsv.api.github.repository.GithubConnectionResourceReader
import com.gsmsv.api.github.service.GithubConnectionCommandService
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.GithubConnectionLoader
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant

@ApiWebMvcTest(GithubConnectionController::class)
class GithubConnectionControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var queryService: GithubConnectionQueryService

    @MockkBean
    private lateinit var commandService: GithubConnectionCommandService

    @MockkBean
    private lateinit var connectionLoader: GithubConnectionLoader

    @MockkBean
    private lateinit var connectionReader: GithubConnectionResourceReader

    @Test
    fun `내 연결 목록은 snake_case로 돌아오고 토큰이 없으면 401이다`() {
        every { queryService.list(Owner.User(ME), any()) } returns
            CursorPage(
                listOf(
                    GithubConnectionSummaryResponse(
                        id = CONNECTION_ID,
                        githubAccount = GithubAccountResponse("octocat", "user"),
                        status = "connected",
                        connectedBy = "홍길동",
                        connectedAt = Instant.parse("2026-10-29T09:00:00Z"),
                        updatedAt = Instant.parse("2026-10-29T09:00:00Z"),
                    ),
                ),
                null,
            )

        mockMvc
            .get("/api/v2/github/connections") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value(CONNECTION_ID) }
                jsonPath("$.items[0].github_account.login") { value("octocat") }
                jsonPath("$.items[0].connected_by") { value("홍길동") }
                jsonPath("$.next_cursor") { value(null) }
            }
        mockMvc.get("/api/v2/github/connections").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `연결 시작은 201과 설치 화면 주소를 돌려준다`() {
        every { commandService.start(UserActor(ME), Owner.User(ME), "/settings") } returns
            GithubConnectionStartResponse(CONNECTION_ID, "connecting", "https://github.com/apps/x/installations/new?state=s1")

        mockMvc
            .post("/api/v2/github/connections") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"redirect":"/settings"}"""
            }.andExpect {
                status { isCreated() }
                jsonPath("$.id") { value(CONNECTION_ID) }
                jsonPath("$.status") { value("connecting") }
                jsonPath("$.authorize_url") { value("https://github.com/apps/x/installations/new?state=s1") }
            }
    }

    @Test
    fun `연결 끊기는 로더를 통과한 연결을 지우고 204다`() {
        val connection = connection()
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.DISCONNECT_GITHUB_CONNECTION, connectionReader)
        } returns connection
        every { commandService.disconnect(connection) } returns Unit

        mockMvc
            .delete("/api/v2/github/connections/$CONNECTION_ID") { bearer(tokens.user(ME)) }
            .andExpect { status { isNoContent() } }
    }

    @Test
    fun `볼 수 없는 연결을 끊으려 하면 404다`() {
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.DISCONNECT_GITHUB_CONNECTION, connectionReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .delete("/api/v2/github/connections/$CONNECTION_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `다시 연결은 200과 새 설치 화면 주소를 돌려준다`() {
        val connection = connection()
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.MANAGE_GITHUB_CONNECTION, connectionReader)
        } returns connection
        every { commandService.reconnect(connection, null) } returns
            GithubConnectionStartResponse(CONNECTION_ID, "connecting", "https://github.com/apps/x/installations/new?state=s2")

        mockMvc
            .post("/api/v2/github/connections/$CONNECTION_ID/reconnect") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("connecting") }
            }
    }

    @Test
    fun `저장소 목록은 로더를 통과한 연결로 조회한다`() {
        val connection = connection()
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.MANAGE_GITHUB_CONNECTION, connectionReader)
        } returns connection
        every { queryService.listRepositories(connection, any()) } returns
            CursorPage(listOf(GithubRepositoryResponse("example/repo", true, "main")), null)

        mockMvc
            .get("/api/v2/github/connections/$CONNECTION_ID/repositories") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].full_name") { value("example/repo") }
                jsonPath("$.items[0].private") { value(true) }
            }
    }

    @Test
    fun `브랜치 목록은 repo 쿼리와 함께 조회한다`() {
        val connection = connection()
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.MANAGE_GITHUB_CONNECTION, connectionReader)
        } returns connection
        every { queryService.listBranches(connection, "example/repo", any()) } returns
            CursorPage(listOf(GithubBranchResponse("main", true)), null)

        mockMvc
            .get("/api/v2/github/connections/$CONNECTION_ID/branches?repo=example/repo") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].name") { value("main") }
                jsonPath("$.items[0].default") { value(true) }
            }
    }

    @Test
    fun `콜백은 인증 없이 302로 리다이렉트한다`() {
        every { commandService.handleCallback("code-1", "999", "install", "s1") } returns
            "https://console.test/settings?github=connected&connection_id=$CONNECTION_ID"

        mockMvc
            .get("/api/v2/github/callback?code=code-1&installation_id=999&setup_action=install&state=s1")
            .andExpect {
                status { isFound() }
                header { string("Location", "https://console.test/settings?github=connected&connection_id=$CONNECTION_ID") }
            }
    }

    private fun connection() = GithubConnection.start(CONNECTION_ID, Owner.User(ME), ME)

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        val CONNECTION_ID = IdGenerator.githubConnectionId()
    }
}
