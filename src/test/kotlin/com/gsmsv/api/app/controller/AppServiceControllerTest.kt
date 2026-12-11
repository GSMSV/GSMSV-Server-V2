package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.ServiceCreatedResponse
import com.gsmsv.api.app.dto.ServiceDetailResponse
import com.gsmsv.api.app.dto.ServiceOperationResource
import com.gsmsv.api.app.dto.ServiceSourceResponse
import com.gsmsv.api.app.dto.ServiceSummaryResponse
import com.gsmsv.api.app.dto.UpdateServiceResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppServiceCommandService
import com.gsmsv.api.app.service.AppServiceQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.dto.OperationRefResponse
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
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.time.Instant

@ApiWebMvcTest(AppServiceController::class)
class AppServiceControllerTest(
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
    private lateinit var serviceReader: AppServiceResourceReader

    @MockkBean
    private lateinit var queryService: AppServiceQueryService

    @MockkBean
    private lateinit var commandService: AppServiceCommandService

    @Test
    fun `서비스 목록은 로더를 통과한 앱으로 조회하고 snake_case로 돌려준다`() {
        val app = app()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, appReader) } returns app
        every { queryService.list(app, any()) } returns
            CursorPage(
                listOf(
                    ServiceSummaryResponse(
                        id = "service-6b1n5m9k",
                        name = "backend",
                        type = "web",
                        status = "active",
                        source = ServiceSourceResponse.Archive,
                        createdAt = Instant.parse("2026-10-29T09:00:00Z"),
                        updatedAt = Instant.parse("2026-10-29T09:00:00Z"),
                    ),
                ),
                null,
            )

        mockMvc
            .get("/api/v2/apps/$GRN/services") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value("service-6b1n5m9k") }
                jsonPath("$.items[0].type") { value("web") }
                jsonPath("$.items[0].status") { value("active") }
                jsonPath("$.items[0].source.type") { value("archive") }
                jsonPath("$.items[0].created_at") { value("2026-10-29T09:00:00Z") }
                jsonPath("$.next_cursor") { value(null) }
            }
    }

    @Test
    fun `볼 수 없는 앱의 서비스 목록은 404다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, appReader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/apps/$GRN/services") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `목록도 토큰이 없으면 401이다`() {
        mockMvc.get("/api/v2/apps/$GRN/services").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `서비스 상세는 GitHub 소스와 permissions를 snake_case로 돌려준다`() {
        val app = app()
        val service = service(app)
        val loaded = LoadedSubResource(app, service)
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.VIEW, appReader, serviceReader)
        } returns loaded
        every { queryService.get(UserActor(ME), app, service) } returns
            ServiceDetailResponse(
                id = SERVICE_ID,
                name = "backend",
                type = "web",
                status = "active",
                source = ServiceSourceResponse.Github("ghc-4p8w2k9m1xza", "example-org/welcome", "backend", listOf("backend/**")),
                startCommand = null,
                isPublic = true,
                subdomain = "welcome-api",
                healthcheckPath = "/actuator/health",
                preDeployCommand = null,
                preDeployTimeoutSec = 600,
                createdAt = Instant.parse("2026-10-29T09:00:00Z"),
                updatedAt = Instant.parse("2026-10-29T09:00:00Z"),
                permissions = mapOf("view" to true, "update" to true, "delete" to true),
            )

        mockMvc
            .get("/api/v2/apps/$GRN/services/$SERVICE_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.id") { value(SERVICE_ID) }
                jsonPath("$.source.type") { value("github") }
                jsonPath("$.source.connection_id") { value("ghc-4p8w2k9m1xza") }
                jsonPath("$.public") { value(true) }
                jsonPath("$.subdomain") { value("welcome-api") }
                jsonPath("$.permissions.view") { value(true) }
                jsonPath("$.permissions.delete") { value(true) }
            }
    }

    @Test
    fun `다른 앱의 서비스 id면 404다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.VIEW, appReader, serviceReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/apps/$GRN/services/$SERVICE_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `GRN 형식이 틀리면 400 INVALID_GRN이다`() {
        mockMvc
            .get("/api/v2/apps/grn:$ME:app-short/services") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_GRN") }
            }
    }

    @Test
    fun `상세도 토큰이 없으면 401이다`() {
        mockMvc.get("/api/v2/apps/$GRN/services/$SERVICE_ID").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `서비스 생성은 201과 id·name·type을 돌려준다`() {
        every { commandService.create(UserActor(ME), GRN, any()) } returns ServiceCreatedResponse(SERVICE_ID, "backend", "web")

        mockMvc
            .post("/api/v2/apps/$GRN/services") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"name":"backend","type":"web","source":{"type":"archive"}}"""
            }.andExpect {
                status { isCreated() }
                jsonPath("$.id") { value(SERVICE_ID) }
                jsonPath("$.name") { value("backend") }
                jsonPath("$.type") { value("web") }
            }
    }

    @Test
    fun `생성 요청 형식이 틀리면 400 VALIDATION_FAILED다`() {
        mockMvc
            .post("/api/v2/apps/$GRN/services") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"name":"","type":"web","source":{"type":"archive"}}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `생성도 토큰이 없으면 401이다`() {
        mockMvc
            .post("/api/v2/apps/$GRN/services") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"name":"backend","type":"web","source":{"type":"archive"}}"""
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `서비스 수정은 200과 바뀐 상세를 돌려준다`() {
        val app = app()
        val service = service(app)
        every { commandService.update(UserActor(ME), GRN, SERVICE_ID, any()) } returns
            UpdateServiceResponse(
                ServiceDetailResponse.from(service, "welcome-api", mapOf("view" to true, "update" to true, "delete" to true)),
            )

        mockMvc
            .patch("/api/v2/apps/$GRN/services/$SERVICE_ID") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"start_command":"run.sh"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.id") { value(SERVICE_ID) }
                jsonPath("$.overridden_by_config_file") { isEmpty() }
            }
    }

    @Test
    fun `수정 요청에 type을 보내면 400 UNKNOWN_FIELD다`() {
        mockMvc
            .patch("/api/v2/apps/$GRN/services/$SERVICE_ID") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"type":"worker"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("UNKNOWN_FIELD") }
            }
    }

    @Test
    fun `수정도 토큰이 없으면 401이다`() {
        mockMvc
            .patch("/api/v2/apps/$GRN/services/$SERVICE_ID") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"start_command":"run.sh"}"""
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `서비스 삭제는 202와 operation·resource를 돌려준다`() {
        every { commandService.beginDeletion(UserActor(ME), GRN, SERVICE_ID, "backend", ME) } returns
            OperationAcceptedResponse(
                OperationRefResponse("op-7w8k9q0p1a2s", "service.delete", "queued", "queued"),
                ServiceOperationResource(SERVICE_ID, "deleting"),
            )

        mockMvc
            .delete("/api/v2/apps/$GRN/services/$SERVICE_ID") {
                bearer(tokens.user(ME))
                header("X-Confirm-Name", "backend")
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.id") { value("op-7w8k9q0p1a2s") }
                jsonPath("$.resource.status") { value("deleting") }
            }
    }

    @Test
    fun `확인 이름이 다르면 삭제는 400이다`() {
        every { commandService.beginDeletion(UserActor(ME), GRN, SERVICE_ID, "다른 이름", ME) } throws
            BusinessException(ErrorCode.CONFIRMATION_MISMATCH)

        mockMvc
            .delete("/api/v2/apps/$GRN/services/$SERVICE_ID") {
                bearer(tokens.user(ME))
                header("X-Confirm-Name", "다른 이름")
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("CONFIRMATION_MISMATCH") }
            }
    }

    @Test
    fun `삭제도 토큰이 없으면 401이다`() {
        mockMvc.delete("/api/v2/apps/$GRN/services/$SERVICE_ID").andExpect { status { isUnauthorized() } }
    }

    private fun app() = App(APP_ID, "앱", Owner.User(ME), ME, Instant.parse("2027-01-01T00:00:00Z"))

    private fun service(app: App) =
        AppService(SERVICE_ID, app, "backend", AppServiceType.WEB, AppServiceSource.Archive, initialIsPublic = true)

    companion object {
        private const val ME = "user-a1b2c3d4e5f6"
        private const val APP_ID = "app-5r8t2y6w3kqm"
        private const val GRN = "grn:$ME:$APP_ID"
        private const val SERVICE_ID = "service-6b1n5m9k"
    }
}
