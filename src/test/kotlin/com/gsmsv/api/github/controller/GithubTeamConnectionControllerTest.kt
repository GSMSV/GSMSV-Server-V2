package com.gsmsv.api.github.controller

import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.dto.GithubConnectionStartResponse
import com.gsmsv.api.github.repository.GithubConnectionResourceReader
import com.gsmsv.api.github.service.GithubConnectionCommandService
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.GithubConnectionLoader
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.service.TeamService
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@ApiWebMvcTest(GithubTeamConnectionController::class)
class GithubTeamConnectionControllerTest(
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

    @MockkBean
    private lateinit var teamLoader: TeamLoader

    @MockkBean
    private lateinit var teamService: TeamService

    @Test
    fun `팀 연결 목록은 팀 로더를 통과해야 한다`() {
        val team = Team(TEAM_ID, "개발팀")
        every { teamLoader.load(UserActor(ME), TEAM_ID, Action.VIEW, teamService) } returns team
        every { queryService.list(Owner.Team(TEAM_ID), any()) } returns CursorPage(emptyList(), null)

        mockMvc.get("/api/v2/teams/$TEAM_ID/github/connections") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
        }
    }

    @Test
    fun `팀 연결 시작은 팀장·DevOps 동작으로 팀 로더를 거친다`() {
        val team = Team(TEAM_ID, "개발팀")
        every { teamLoader.load(UserActor(ME), TEAM_ID, Action.MANAGE_GITHUB_CONNECTION, teamService) } returns team
        every { commandService.start(UserActor(ME), Owner.Team(TEAM_ID), null) } returns
            GithubConnectionStartResponse(CONNECTION_ID, "connecting", "https://github.com/apps/x/installations/new?state=s1")

        mockMvc
            .post("/api/v2/teams/$TEAM_ID/github/connections") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isCreated() } }
    }

    @Test
    fun `팀 연결 시작에 팀장·DevOps 권한이 없으면 403이다`() {
        every { teamLoader.load(UserActor(ME), TEAM_ID, Action.MANAGE_GITHUB_CONNECTION, teamService) } throws
            BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .post("/api/v2/teams/$TEAM_ID/github/connections") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `다른 팀의 연결 id로 끊으려 하면 404다`() {
        val otherTeamConnection = GithubConnection.start(CONNECTION_ID, Owner.Team(OTHER_TEAM_ID), ME)
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.DISCONNECT_GITHUB_CONNECTION, connectionReader)
        } returns otherTeamConnection

        mockMvc
            .delete("/api/v2/teams/$TEAM_ID/github/connections/$CONNECTION_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `같은 팀의 연결 id면 끊을 수 있고 204다`() {
        val connection = GithubConnection.start(CONNECTION_ID, Owner.Team(TEAM_ID), ME)
        every {
            connectionLoader.load(UserActor(ME), CONNECTION_ID, Action.DISCONNECT_GITHUB_CONNECTION, connectionReader)
        } returns connection
        every { commandService.disconnect(connection) } returns Unit

        mockMvc
            .delete("/api/v2/teams/$TEAM_ID/github/connections/$CONNECTION_ID") { bearer(tokens.user(ME)) }
            .andExpect { status { isNoContent() } }
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-c3d4e5f6g7h8"
        const val OTHER_TEAM_ID = "team-d4e5f6g7h8j9"
        val CONNECTION_ID = IdGenerator.githubConnectionId()
    }
}
