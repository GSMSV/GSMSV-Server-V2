package com.gsmsv.api.app.controller

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.DeploymentOperationResource
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.ArchiveDeploymentService
import com.gsmsv.api.app.service.ConsoleDeploymentService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import java.time.Instant

@ApiWebMvcTest(AppDeploymentController::class)
class AppDeploymentControllerTest(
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
    private lateinit var archiveDeploymentService: ArchiveDeploymentService

    @MockkBean
    private lateinit var consoleDeploymentService: ConsoleDeploymentService

    private val app = App(APP_ID, "앱", Owner.User(ME), ME, Instant.parse("2027-01-01T00:00:00Z"))
    private val service = AppService(SERVICE_ID, app, "backend", AppServiceType.WEB, AppServiceSource.Archive)

    @Test
    fun `압축 파일을 올리면 202와 operation·resource를 돌려준다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.CREATE, appReader, serviceReader)
        } returns LoadedSubResource(app, service)
        val operation = Operation(OPERATION_ID, OperationType.DEPLOYMENT_CREATE, GRN, app.owner, ME, Instant.now())
        every { archiveDeploymentService.deploy(app, service, ENV_ID, any(), ME) } returns
            OperationAcceptedResponse.of(operation, DeploymentOperationResource(DEPLOYMENT_ID, "queued", "archive"))

        mockMvc
            .multipart(PATH) {
                bearer(tokens.user(ME))
                file(MockMultipartFile("file", "site.zip", "application/zip", byteArrayOf(1, 2, 3)))
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.id") { value(OPERATION_ID) }
                jsonPath("$.operation.type") { value("deployment.create") }
                jsonPath("$.operation.status") { value("queued") }
                jsonPath("$.resource.id") { value(DEPLOYMENT_ID) }
                jsonPath("$.resource.status") { value("queued") }
                jsonPath("$.resource.trigger") { value("archive") }
            }
    }

    @Test
    fun `file 파트가 없으면 서비스가 판단하도록 null로 넘긴다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.CREATE, appReader, serviceReader)
        } returns LoadedSubResource(app, service)
        every { archiveDeploymentService.deploy(app, service, ENV_ID, null, ME) } throws
            BusinessException(ErrorCode.VALIDATION_FAILED)

        mockMvc
            .multipart(PATH) {
                bearer(tokens.user(ME))
                file(MockMultipartFile("other", "site.zip", "application/zip", byteArrayOf(1)))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `권한이 없으면 로더의 403을 돌려준다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.CREATE, appReader, serviceReader)
        } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .multipart(PATH) {
                bearer(tokens.user(ME))
                file(MockMultipartFile("file", "site.zip", "application/zip", byteArrayOf(1)))
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("ACCESS_DENIED") }
            }
    }

    @Test
    fun `토큰이 없으면 401이다`() {
        mockMvc
            .multipart(PATH) { file(MockMultipartFile("file", "site.zip", "application/zip", byteArrayOf(1))) }
            .andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `콘솔 배포는 고른 커밋을 넘기고 202와 trigger console을 돌려준다`() {
        givenLoaded()
        every { consoleDeploymentService.deploy(app, service, ENV_ID, SHA, ME) } returns
            OperationAcceptedResponse.of(operation(), DeploymentOperationResource(DEPLOYMENT_ID, "queued", "console"))

        mockMvc
            .post(CONSOLE_PATH) {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"commit":"$SHA"}"""
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.id") { value(OPERATION_ID) }
                jsonPath("$.operation.type") { value("deployment.create") }
                jsonPath("$.resource.id") { value(DEPLOYMENT_ID) }
                jsonPath("$.resource.status") { value("queued") }
                jsonPath("$.resource.trigger") { value("console") }
            }
    }

    @Test
    fun `콘솔 배포 본문이 없으면 커밋 없이 넘긴다`() {
        givenLoaded()
        every { consoleDeploymentService.deploy(app, service, ENV_ID, null, ME) } returns
            OperationAcceptedResponse.of(operation(), DeploymentOperationResource(DEPLOYMENT_ID, "queued", "console"))

        mockMvc.post(CONSOLE_PATH) { bearer(tokens.user(ME)) }.andExpect { status { isAccepted() } }

        verify { consoleDeploymentService.deploy(app, service, ENV_ID, null, ME) }
    }

    @Test
    fun `콘솔 배포 커밋 형식이 틀리면 400 VALIDATION_FAILED다`() {
        mockMvc
            .post(CONSOLE_PATH) {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"commit":"3f2a9c1"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `정지된 앱이면 서비스의 409 APP_SUSPENDED를 돌려준다`() {
        givenLoaded()
        every { consoleDeploymentService.deploy(app, service, ENV_ID, null, ME) } throws BusinessException(ErrorCode.APP_SUSPENDED)

        mockMvc.post(CONSOLE_PATH) { bearer(tokens.user(ME)) }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("APP_SUSPENDED") }
        }
    }

    @Test
    fun `콘솔 배포 권한이 없으면 로더의 403을 돌려준다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.CREATE, appReader, serviceReader)
        } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc.post(CONSOLE_PATH) { bearer(tokens.user(ME)) }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("ACCESS_DENIED") }
        }
    }

    @Test
    fun `콘솔 배포는 Idempotency-Key를 받는다`() {
        val method = AppDeploymentController::class.java.methods.single { it.name == "deployFromConsole" }

        assertTrue(method.isAnnotationPresent(Idempotent::class.java))
    }

    private fun givenLoaded() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, SERVICE_ID, Action.CREATE, appReader, serviceReader)
        } returns LoadedSubResource(app, service)
    }

    private fun operation() = Operation(OPERATION_ID, OperationType.DEPLOYMENT_CREATE, GRN, app.owner, ME, Instant.now())

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val GRN = "grn:$ME:$APP_ID"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val ENV_ID = "env-6b1n5m9k"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val DEPLOYMENT_ID = "deployment-8q4n6c3v"
        const val PATH = "/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID/archive"
        const val CONSOLE_PATH = "/api/v2/apps/$GRN/services/$SERVICE_ID/envs/$ENV_ID/deployments"
        const val SHA = "3f2a9c1e7b4d6a8f0e2c4b6d8a0f1e3c5b7d9a1f"
    }
}
