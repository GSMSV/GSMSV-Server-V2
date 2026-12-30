package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.CellDetailResponse
import com.gsmsv.api.app.dto.UpdateCellResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppCellCommandService
import com.gsmsv.api.app.service.AppCellQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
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

@ApiWebMvcTest(AppCellController::class)
class AppCellControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var subResourceLoader: SubResourceLoader

    @MockkBean
    private lateinit var appReader: AppResourceReader

    @MockkBean
    private lateinit var serviceReader: AppServiceResourceReader

    @MockkBean
    private lateinit var queryService: AppCellQueryService

    @MockkBean
    private lateinit var commandService: AppCellCommandService

    @Test
    fun `칸 상세는 200과 permissions를 snake_case로 돌려준다`() {
        val app = app()
        val service = service(app)
        val loaded = LoadedSubResource(app, service)
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.VIEW, appReader, serviceReader)
        } returns loaded
        every { queryService.get(UserActor(ME), app, service, ENV_ID) } returns
            CellDetailResponse(
                serviceId = SERVICE_ID,
                envId = ENV_ID,
                status = "unknown",
                url = "https://welcome-api.example.com",
                subdomain = "welcome-api",
                memoryMb = 512,
                cpu = 0.5,
                alwaysOn = false,
                runInNonProduction = false,
                database = null,
                variables = emptyList(),
                currentDeployment = null,
                restartCount = 0,
                permissions = mapOf("view" to true, "update" to true),
            )

        mockMvc
            .get("/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.service_id") { value(SERVICE_ID) }
                jsonPath("$.env_id") { value(ENV_ID) }
                jsonPath("$.memory_mb") { value(512) }
                jsonPath("$.always_on") { value(false) }
                jsonPath("$.run_in_non_production") { value(false) }
                jsonPath("$.permissions.update") { value(true) }
            }
    }

    @Test
    fun `다른 앱의 서비스 id면 404다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.VIEW, appReader, serviceReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `상세도 토큰이 없으면 401이다`() {
        mockMvc.get("/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `칸 설정 수정은 200과 restart_required를 돌려준다`() {
        val app = app()
        val service = service(app)
        val loaded = LoadedSubResource(app, service)
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.UPDATE, appReader, serviceReader)
        } returns loaded
        every { commandService.update(UserActor(ME), app, service, ENV_ID, any()) } returns
            UpdateCellResponse(
                CellDetailResponse(
                    serviceId = SERVICE_ID,
                    envId = ENV_ID,
                    status = "unknown",
                    url = null,
                    subdomain = null,
                    memoryMb = 768,
                    cpu = 0.5,
                    alwaysOn = false,
                    runInNonProduction = false,
                    database = null,
                    variables = emptyList(),
                    currentDeployment = null,
                    restartCount = 0,
                    permissions = mapOf("view" to true, "update" to true),
                ),
                restartRequired = true,
            )

        mockMvc
            .patch("/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"memory_mb":768}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.memory_mb") { value(768) }
                jsonPath("$.restart_required") { value(true) }
            }
    }

    @Test
    fun `worker의 상시 실행 변경은 400 VALIDATION_FAILED다`() {
        val app = app()
        val service = service(app)
        val loaded = LoadedSubResource(app, service)
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.UPDATE, appReader, serviceReader)
        } returns loaded
        every { commandService.update(UserActor(ME), app, service, ENV_ID, any()) } throws
            BusinessException(ErrorCode.VALIDATION_FAILED)

        mockMvc
            .patch("/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"always_on":true}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `수정도 토큰이 없으면 401이다`() {
        mockMvc
            .patch("/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"memory_mb":768}"""
            }.andExpect { status { isUnauthorized() } }
    }

    private fun app() = App(APP_ID, "앱", Owner.User(ME), ME, java.time.Instant.parse("2027-01-01T00:00:00Z"))

    private fun service(app: App) = AppService(SERVICE_ID, app, "backend", AppServiceType.WEB, AppServiceSource.Archive)

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val GRN = "grn:$ME:$APP_ID"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val ENV_ID = "env-6b1n5m9k"
    }
}
