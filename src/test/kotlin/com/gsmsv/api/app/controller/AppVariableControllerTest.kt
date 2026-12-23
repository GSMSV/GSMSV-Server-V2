package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.PutVariableRequest
import com.gsmsv.api.app.dto.PutVariableResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppVariableService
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
import io.mockk.just
import io.mockk.runs
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.put
import java.time.Instant

@ApiWebMvcTest(AppVariableController::class)
class AppVariableControllerTest(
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
    private lateinit var variableService: AppVariableService

    private val app = App(APP_ID, "앱", Owner.User(ME), ME, Instant.parse("2027-01-01T00:00:00Z"))
    private val service = AppService(SERVICE_ID, app, "backend", AppServiceType.WEB, AppServiceSource.Archive)

    private fun loaderAllows() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.UPDATE, appReader, serviceReader)
        } returns LoadedSubResource(app, service)
    }

    @Test
    fun `비밀 변수를 넣으면 200과 value null, restarting을 돌려준다`() {
        loaderAllows()
        every {
            variableService.put(UserActor(ME), app, service, ENV_ID, "API_KEY", PutVariableRequest("s3cr3t", secret = true))
        } returns PutVariableResponse("API_KEY", secret = true, value = null, restarting = true)

        mockMvc
            .put("$BASE/API_KEY") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"value":"s3cr3t","secret":true}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.name") { value("API_KEY") }
                jsonPath("$.secret") { value(true) }
                jsonPath("$.value") { value(null as Any?) }
                jsonPath("$.restarting") { value(true) }
            }
    }

    @Test
    fun `secret이 없으면 400이다`() {
        loaderAllows()

        mockMvc
            .put("$BASE/API_KEY") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"value":"x"}"""
            }.andExpect { status { isBadRequest() } }

        verify(exactly = 0) { variableService.put(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `예약 이름은 400 RESERVED_NAME이다`() {
        loaderAllows()
        every { variableService.put(any(), any(), any(), any(), "PORT", any()) } throws BusinessException(ErrorCode.RESERVED_NAME)

        mockMvc
            .put("$BASE/PORT") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"value":"8080","secret":false}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("RESERVED_NAME") }
            }
    }

    @Test
    fun `칸 합계를 넘으면 413 PAYLOAD_TOO_LARGE다`() {
        loaderAllows()
        every { variableService.put(any(), any(), any(), any(), any(), any()) } throws
            BusinessException(ErrorCode.PAYLOAD_TOO_LARGE, details = mapOf("limit" to 32768, "used" to 40000))

        mockMvc
            .put("$BASE/BIG") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"value":"x","secret":false}"""
            }.andExpect {
                status { isPayloadTooLarge() }
                jsonPath("$.code") { value("PAYLOAD_TOO_LARGE") }
            }
    }

    @Test
    fun `팀 일반 팀원은 403이다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.UPDATE, appReader, serviceReader)
        } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .put("$BASE/API_KEY") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"value":"x","secret":false}"""
            }.andExpect { status { isForbidden() } }

        verify(exactly = 0) { variableService.put(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `변수를 지우면 204다`() {
        loaderAllows()
        every { variableService.delete(UserActor(ME), app, service, ENV_ID, "DB_USER") } just runs

        mockMvc.delete("$BASE/DB_USER") { bearer(tokens.user(ME)) }.andExpect { status { isNoContent() } }
    }

    @Test
    fun `토큰이 없으면 401이다`() {
        mockMvc.delete("$BASE/DB_USER").andExpect { status { isUnauthorized() } }
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val GRN = "grn:$ME:$APP_ID"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val ENV_ID = "env-6b1n5m9k"
        const val BASE = "/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID/variables"
    }
}
