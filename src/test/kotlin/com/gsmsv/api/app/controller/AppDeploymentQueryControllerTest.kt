package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.dto.DeploymentDetailResponse
import com.gsmsv.api.app.dto.DeploymentSummaryResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.DeploymentResourceReader
import com.gsmsv.api.app.service.DeploymentFilter
import com.gsmsv.api.app.service.DeploymentQueryService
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
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ByteArrayResource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant

@ApiWebMvcTest(AppDeploymentQueryController::class)
class AppDeploymentQueryControllerTest(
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
    private lateinit var deploymentReader: DeploymentResourceReader

    @MockkBean
    private lateinit var queryService: DeploymentQueryService

    private val app = App(APP_ID, "앱", Owner.User(ME), ME, Instant.parse("2027-01-01T00:00:00Z"))
    private val deployment =
        Deployment(
            id = DEPLOYMENT_ID,
            appId = APP_ID,
            serviceId = SERVICE_ID,
            environmentId = ENV_ID,
            trigger = DeploymentTrigger.CONSOLE,
            archiveKey = null,
            createdBy = ME,
            commitSha = SHA,
            initialCreatedAt = Instant.parse("2026-11-02T09:00:00Z"),
        )

    @Test
    fun `목록은 칸·상태 조건을 넘기고 계약 모양으로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, appReader) } returns app
        val filter = DeploymentFilter(SERVICE_ID, ENV_ID, DeploymentStatus.QUEUED)
        every { queryService.list(app, filter, any()) } returns
            CursorPage(listOf(DeploymentSummaryResponse.from(deployment, "홍길동")), null)

        mockMvc
            .get("$BASE?service_id=$SERVICE_ID&env_id=$ENV_ID&status=queued&limit=5") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value(DEPLOYMENT_ID) }
                jsonPath("$.items[0].service_id") { value(SERVICE_ID) }
                jsonPath("$.items[0].env_id") { value(ENV_ID) }
                jsonPath("$.items[0].status") { value("queued") }
                jsonPath("$.items[0].skip_reason") { value(null) }
                jsonPath("$.items[0].trigger") { value("console") }
                jsonPath("$.items[0].commit.sha") { value(SHA) }
                jsonPath("$.items[0].commit.message") { value(null) }
                jsonPath("$.items[0].commit.branch") { value(null) }
                jsonPath("$.items[0].image") { value(null) }
                jsonPath("$.items[0].sender.github_login") { value(null) }
                jsonPath("$.items[0].sender.gsmsv_name") { value("홍길동") }
                jsonPath("$.items[0].created_at") { value("2026-11-02T09:00:00Z") }
                jsonPath("$.next_cursor") { value(null) }
            }
        verify { queryService.list(app, filter, match { it.limit == 5 }) }
    }

    @Test
    fun `목록의 상태 값이 계약에 없으면 400 VALIDATION_FAILED다`() {
        mockMvc.get("$BASE?status=awaiting_approval") { bearer(tokens.user(ME)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("VALIDATION_FAILED") }
            jsonPath("$.details.fields[0].field") { value("status") }
        }
    }

    @Test
    fun `목록의 서비스 id 형식이 틀리면 400 INVALID_RESOURCE_ID다`() {
        mockMvc.get("$BASE?service_id=service-XYZ") { bearer(tokens.user(ME)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_RESOURCE_ID") }
        }
        verify(exactly = 0) { loader.load(any(), any(), any(), any<AppResourceReader>()) }
    }

    @Test
    fun `상세는 단계와 승인 칸을 담는다`() {
        givenLoaded()
        every { queryService.get(deployment) } returns DeploymentDetailResponse.from(deployment, "홍길동")

        mockMvc.get("$BASE/$DEPLOYMENT_ID") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.id") { value(DEPLOYMENT_ID) }
            jsonPath("$.steps.length()") { value(5) }
            jsonPath("$.steps[0].name") { value("ci") }
            jsonPath("$.steps[0].status") { value("not_required") }
            jsonPath("$.steps[2].name") { value("build") }
            jsonPath("$.steps[2].status") { value("pending") }
            jsonPath("$.steps[2].builder") { value(null) }
            jsonPath("$.steps[2].duration_seconds") { value(null) }
            jsonPath("$.approval") { value(null) }
            jsonPath("$.updated_at") { exists() }
        }
    }

    @Test
    fun `다른 앱의 배포 id면 로더의 404를 돌려준다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, DEPLOYMENT_ID, Action.VIEW, appReader, deploymentReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc.get("$BASE/$DEPLOYMENT_ID") { bearer(tokens.user(ME)) }.andExpect { status { isNotFound() } }
        mockMvc.get("$BASE/$DEPLOYMENT_ID/build-logs") { bearer(tokens.user(ME)) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `빌드 로그는 저장된 내용을 text plain으로 준다`() {
        givenLoaded()
        every { queryService.findBuildLog(deployment) } returns ByteArrayResource("Step 1/2 : FROM base\n".toByteArray())

        mockMvc.get("$BASE/$DEPLOYMENT_ID/build-logs") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            content { contentType("text/plain;charset=UTF-8") }
            content { string("Step 1/2 : FROM base\n") }
        }
    }

    @Test
    fun `빌드 로그가 아직 없으면 빈 본문으로 200이다`() {
        givenLoaded()
        every { queryService.findBuildLog(deployment) } returns null

        mockMvc.get("$BASE/$DEPLOYMENT_ID/build-logs") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            content { string("") }
        }
    }

    @Test
    fun `권한이 없으면 로더의 403을 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, appReader) } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc.get(BASE) { bearer(tokens.user(ME)) }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("ACCESS_DENIED") }
        }
    }

    @Test
    fun `토큰이 없으면 401이다`() {
        mockMvc.get(BASE).andExpect { status { isUnauthorized() } }
    }

    private fun givenLoaded() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, DEPLOYMENT_ID, Action.VIEW, appReader, deploymentReader)
        } returns LoadedSubResource(app, deployment)
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val GRN = "grn:$ME:$APP_ID"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val ENV_ID = "env-6b1n5m9k"
        const val DEPLOYMENT_ID = "deployment-8q4n6c3v"
        const val SHA = "3f2a9c1e7b4d6a8f0e2c4b6d8a0f1e3c5b7d9a1f"
        const val BASE = "/api/v2/apps/$GRN/deployments"
    }
}
