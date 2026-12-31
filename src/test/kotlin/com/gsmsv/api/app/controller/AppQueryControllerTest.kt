package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.dto.AppSummaryResponse
import com.gsmsv.api.app.dto.CreateAppResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.service.AppCommandService
import com.gsmsv.api.app.service.AppQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.OwnerResponse
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.team.service.TeamService
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import java.time.Instant

@ApiWebMvcTest(AppController::class)
class AppQueryControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @Test
    fun `앱 수정은 이름만 받고 상세 응답을 반환한다`() {
        val app = App(APP_ID, "이전 이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { resourceLoader.load(UserActor(USER_ID), GRN, Action.UPDATE, reader) } returns app
        every { commands.rename(UserActor(USER_ID), GRN, "새 이름") } answers {
            app.rename("새 이름")
            detail(app)
        }

        mockMvc
            .patch("/api/v2/apps/$GRN") {
                bearer(tokens.user(USER_ID))
                contentType = org.springframework.http.MediaType.APPLICATION_JSON
                content = """{"name":"새 이름"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.name") { value("새 이름") }
                jsonPath("$.envs.length()") { value(1) }
            }

        mockMvc
            .patch("/api/v2/apps/$GRN") {
                bearer(tokens.user(USER_ID))
                contentType = org.springframework.http.MediaType.APPLICATION_JSON
                content = """{"name":"새 이름","pr_preview":{"enabled":true}}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("UNKNOWN_FIELD") }
            }
    }

    @Test
    fun `앱 삭제는 멱등성 키 없이도 202 작업 응답을 반환한다`() {
        val app = App(APP_ID, "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        val operation = Operation("op-7w8k9q0p1a2s", OperationType.APP_DELETE, GRN, app.owner, USER_ID, Instant.now())
        every { resourceLoader.load(UserActor(USER_ID), GRN, Action.DELETE, reader) } returns app
        every { commands.beginDeletion(UserActor(USER_ID), GRN, USER_ID, "이름") } answers {
            app.beginDeletion()
            OperationAcceptedResponse.of(operation, detail(app))
        }

        mockMvc
            .delete("/api/v2/apps/$GRN") {
                bearer(tokens.user(USER_ID))
                header("X-Confirm-Name", "이름")
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.type") { value("app.delete") }
                jsonPath("$.resource.status") { value("deleting") }
            }
    }

    private fun detail(app: App) = CreateAppResponse.from(app, "사용자", "사용자", mapOf("delete" to true))

    @MockkBean private lateinit var commands: AppCommandService

    @MockkBean private lateinit var queries: AppQueryService

    @MockkBean private lateinit var teams: TeamService

    @MockkBean private lateinit var teamLoader: TeamLoader

    @MockkBean private lateinit var resourceLoader: ServiceResourceLoader

    @MockkBean private lateinit var reader: AppResourceReader

    @Test
    fun `앱 목록은 owner가 없으면 전부를 조회하고 인증이 필요하다`() {
        every { queries.list(UserActor(USER_ID), null, any()) } returns CursorPage(emptyList(), null)

        mockMvc.get("/api/v2/apps") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.next_cursor") { value(null) }
        }
        mockMvc.get("/api/v2/apps").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `앱 목록의 owner는 me와 팀 id를 받는다`() {
        every { queries.list(UserActor(USER_ID), Owner.User(USER_ID), any()) } returns CursorPage(emptyList(), null)
        every { queries.list(UserActor(USER_ID), Owner.Team(TEAM_ID), any()) } returns CursorPage(emptyList(), null)

        mockMvc.get("/api/v2/apps?owner=me") { bearer(tokens.user(USER_ID)) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v2/apps?owner=$TEAM_ID") { bearer(tokens.user(USER_ID)) }.andExpect { status { isOk() } }

        verify(exactly = 1) { queries.list(UserActor(USER_ID), Owner.User(USER_ID), any()) }
        verify(exactly = 1) { queries.list(UserActor(USER_ID), Owner.Team(TEAM_ID), any()) }
    }

    @Test
    fun `볼 수 없는 팀 목록은 404다`() {
        every { queries.list(UserActor(USER_ID), Owner.Team(TEAM_ID), any()) } throws
            BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc.get("/api/v2/apps?owner=$TEAM_ID") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
        }
    }

    @Test
    fun `없앤 팀 앱 목록 경로는 받지 않는다`() {
        mockMvc.get("/api/v2/teams/$TEAM_ID/apps") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isMethodNotAllowed() }
        }
    }

    @Test
    fun `잘못된 owner와 페이지 쿼리는 400이다`() {
        listOf("team-bad", "", USER_ID).forEach { owner ->
            mockMvc.get("/api/v2/apps?owner=$owner") { bearer(tokens.user(USER_ID)) }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_RESOURCE_ID") }
            }
        }
        mockMvc.get("/api/v2/apps?limit=0") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("VALIDATION_FAILED") }
        }
        every { queries.list(UserActor(USER_ID), null, any()) } throws BusinessException(ErrorCode.INVALID_CURSOR)
        mockMvc.get("/api/v2/apps?cursor=bad") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_CURSOR") }
        }
    }

    @Test
    fun `앱 상세와 목록의 created_by는 보일 수 없으면 null로 나간다`() {
        val app = App(APP_ID, "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        val summary =
            AppSummaryResponse(
                grn = GRN,
                id = APP_ID,
                name = "이름",
                owner = OwnerResponse.of(app.owner, "사용자"),
                status = app.status,
                createdBy = null,
                createdAt = app.createdAt,
                updatedAt = app.updatedAt,
                expiresAt = app.expiresAt,
                permissions = mapOf("delete" to true),
            )
        every { queries.list(UserActor(USER_ID), null, any()) } returns CursorPage(listOf(summary), null)
        every { resourceLoader.load(UserActor(USER_ID), GRN, Action.VIEW, reader) } returns app
        every { queries.get(UserActor(USER_ID), app) } returnsMany
            listOf(detail(app), CreateAppResponse.from(app, "사용자", "", mapOf("delete" to true)))

        mockMvc.get("/api/v2/apps") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isOk() }
            content { string(containsString(""""created_by":null""")) }
        }
        mockMvc.get("/api/v2/apps/$GRN") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isOk() }
            jsonPath("$.created_by.name") { value("사용자") }
        }
        mockMvc.get("/api/v2/apps/$GRN") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isOk() }
            content { string(containsString(""""created_by":null""")) }
        }
    }

    @Test
    fun `잘못된 GRN은 400이고 보이지 않는 앱은 404다`() {
        mockMvc.get("/api/v2/apps/grn:$USER_ID:app-short") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_GRN") }
        }
        every { resourceLoader.load(UserActor(USER_ID), GRN, Action.VIEW, reader) } throws
            BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        mockMvc.get("/api/v2/apps/$GRN") { bearer(tokens.user(USER_ID)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
        }
    }

    companion object {
        private const val USER_ID = "user-a1b2c3d4e5f6"
        private const val TEAM_ID = "team-4p8w2k9m1xza"
        private const val GRN = "grn:$USER_ID:app-5r8t2y6w3kqm"
        private const val APP_ID = "app-5r8t2y6w3kqm"
    }
}
