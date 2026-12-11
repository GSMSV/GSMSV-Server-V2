package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.dto.EnvironmentCellResponse
import com.gsmsv.api.app.dto.EnvironmentDetailResponse
import com.gsmsv.api.app.dto.EnvironmentSummaryResponse
import com.gsmsv.api.app.repository.AppEnvironmentResourceReader
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.service.AppEnvironmentCommandService
import com.gsmsv.api.app.service.AppEnvironmentQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import java.time.Instant

@ApiWebMvcTest(AppEnvironmentController::class)
class AppEnvironmentControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var loader: ServiceResourceLoader

    @MockkBean
    private lateinit var subResourceLoader: SubResourceLoader

    @MockkBean
    private lateinit var appReader: AppResourceReader

    @MockkBean
    private lateinit var environmentReader: AppEnvironmentResourceReader

    @MockkBean
    private lateinit var queryService: AppEnvironmentQueryService

    @MockkBean
    private lateinit var commandService: AppEnvironmentCommandService

    @Test
    fun `환경 목록은 로더를 통과한 앱으로 조회하고 snake_case로 돌려준다`() {
        val app = app()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, appReader) } returns app
        every { queryService.list(app, any()) } returns
            CursorPage(
                listOf(
                    EnvironmentSummaryResponse(
                        id = "env-6b1n5m9k",
                        name = "production",
                        kind = "standard",
                        branch = null,
                        autoDeploy = true,
                        waitForCi = false,
                        createdAt = Instant.parse("2026-10-29T09:00:00Z"),
                        updatedAt = Instant.parse("2026-10-29T09:00:00Z"),
                    ),
                ),
                null,
            )

        mockMvc
            .get("/api/v2/apps/$GRN/envs") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value("env-6b1n5m9k") }
                jsonPath("$.items[0].auto_deploy") { value(true) }
                jsonPath("$.items[0].wait_for_ci") { value(false) }
                jsonPath("$.next_cursor") { value(null) }
            }
        mockMvc.get("/api/v2/apps/$GRN/envs").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `볼 수 없는 앱의 환경 목록은 404다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, appReader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/apps/$GRN/envs") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `환경 상세는 칸 목록과 permissions를 snake_case로 돌려준다`() {
        val app = app()
        val environment = AppEnvironment(ENV_ID, app, "production")
        val loaded = LoadedSubResource(app, environment)
        every {
            subResourceLoader.load(UserActor(ME), GRN, ENV_ID, Action.VIEW, appReader, environmentReader)
        } returns loaded
        every { queryService.get(UserActor(ME), app, environment) } returns
            EnvironmentDetailResponse(
                id = ENV_ID,
                name = "production",
                kind = "standard",
                branch = null,
                autoDeploy = true,
                waitForCi = false,
                cells = listOf(EnvironmentCellResponse("service-6b1n5m9k", 512, false)),
                createdAt = Instant.parse("2026-10-29T09:00:00Z"),
                updatedAt = Instant.parse("2026-10-29T09:00:00Z"),
                permissions = mapOf("view" to true, "update" to true, "delete" to false),
            )

        mockMvc
            .get("/api/v2/apps/$GRN/envs/$ENV_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.id") { value(ENV_ID) }
                jsonPath("$.cells[0].service_id") { value("service-6b1n5m9k") }
                jsonPath("$.cells[0].memory_mb") { value(512) }
                jsonPath("$.cells[0].always_on") { value(false) }
                jsonPath("$.permissions.delete") { value(false) }
            }
    }

    @Test
    fun `다른 앱의 환경 id면 404다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, ENV_ID, Action.VIEW, appReader, environmentReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/apps/$GRN/envs/$ENV_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `GRN 형식이 틀리면 400 INVALID_GRN이다`() {
        mockMvc
            .get("/api/v2/apps/grn:$ME:app-short/envs") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_GRN") }
            }
    }

    @Test
    fun `환경 수정은 200과 바뀐 상세를 돌려준다`() {
        every { commandService.update(UserActor(ME), GRN, ENV_ID, any()) } returns
            EnvironmentDetailResponse(
                id = ENV_ID,
                name = "production",
                kind = "standard",
                branch = "develop",
                autoDeploy = true,
                waitForCi = false,
                cells = emptyList(),
                createdAt = Instant.parse("2026-10-29T09:00:00Z"),
                updatedAt = Instant.parse("2026-10-29T09:00:00Z"),
                permissions = mapOf("view" to true, "update" to true),
            )

        mockMvc
            .patch("/api/v2/apps/$GRN/envs/$ENV_ID") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"branch":"develop"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.id") { value(ENV_ID) }
                jsonPath("$.branch") { value("develop") }
            }
    }

    @Test
    fun `수정 요청에 아무 필드도 없으면 400 VALIDATION_FAILED다`() {
        every { commandService.update(UserActor(ME), GRN, ENV_ID, any()) } throws
            BusinessException(ErrorCode.VALIDATION_FAILED)

        mockMvc
            .patch("/api/v2/apps/$GRN/envs/$ENV_ID") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `수정도 토큰이 없으면 401이다`() {
        mockMvc
            .patch("/api/v2/apps/$GRN/envs/$ENV_ID") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"branch":"develop"}"""
            }.andExpect { status { isUnauthorized() } }
    }

    private fun app() = App(APP_ID, "앱", Owner.User(ME), ME, Instant.parse("2027-01-01T00:00:00Z"))

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val GRN = "grn:$ME:$APP_ID"
        const val ENV_ID = "env-6b1n5m9k"
    }
}
