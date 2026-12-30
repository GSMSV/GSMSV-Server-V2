package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.transaction.PlatformTransactionManager
import java.time.Instant

class ConsoleDeploymentServiceTest {
    private val cellQueryService = mockk<AppCellQueryService>()
    private val deploymentRepository = mockk<DeploymentRepository>()
    private val operationService = mockk<OperationService>()
    private val githubConnectionQueryService = mockk<GithubConnectionQueryService>()
    private val transactionManager = mockk<PlatformTransactionManager>(relaxed = true)
    private val retentionService = mockk<DeploymentRetentionService>(relaxed = true)
    private val service =
        ConsoleDeploymentService(
            cellQueryService,
            deploymentRepository,
            operationService,
            githubConnectionQueryService,
            retentionService,
            transactionManager,
        )

    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val production = app.environments.single().apply { changeBranch("main") }
    private val githubService =
        AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Github(CONNECTION_ID, REPO))
    private val imageService =
        AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Image(IMAGE))
    private val archiveService = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
    private val saved = slot<Deployment>()

    init {
        every { cellQueryService.loadEnvironment(app, production.id) } returns production
        every { cellQueryService.loadCell(any(), production) } answers { AppCell.of(firstArg(), production) }
        every { deploymentRepository.save(capture(saved)) } answers { firstArg() }
        every { operationService.register(OperationType.DEPLOYMENT_CREATE, app, any<Deployment>(), USER_ID) } answers {
            Operation(OPERATION_ID, OperationType.DEPLOYMENT_CREATE, "grn:$USER_ID:$APP_ID", app.owner, USER_ID, Instant.now())
        }
        every { githubConnectionQueryService.findBranchHead(CONNECTION_ID, app.owner, REPO, "main") } returns HEAD_SHA
    }

    @Test
    fun `커밋을 고르지 않으면 환경 브랜치 최신 커밋으로 console 배포 기록과 작업을 만든다`() {
        val response = service.deploy(app, githubService, production.id, null, USER_ID)

        val deployment = saved.captured
        IdParser.parseSubResourceId(deployment.id, SubResourceType.DEPLOYMENT)
        assertEquals(DeploymentTrigger.CONSOLE, deployment.trigger)
        assertEquals(DeploymentStatus.QUEUED, deployment.status)
        assertEquals(HEAD_SHA, deployment.commitSha)
        assertNull(deployment.image)
        assertNull(deployment.archiveKey)
        assertEquals(SERVICE_ID, deployment.serviceId)
        assertEquals(production.id, deployment.environmentId)
        assertEquals(USER_ID, deployment.createdBy)
        assertEquals(deployment.id, response.resource.id)
        assertEquals("queued", response.resource.status)
        assertEquals("console", response.resource.trigger)
        assertEquals("deployment.create", response.operation.type)
        verify { retentionService.trim(SERVICE_ID, production.id) }
    }

    @Test
    fun `고른 커밋이 환경 브랜치에 있으면 그 커밋으로 배포한다`() {
        every { githubConnectionQueryService.isCommitOnBranch(CONNECTION_ID, app.owner, REPO, "main", OLD_SHA) } returns true

        service.deploy(app, githubService, production.id, OLD_SHA, USER_ID)

        assertEquals(OLD_SHA, saved.captured.commitSha)
        verify(exactly = 0) { githubConnectionQueryService.findBranchHead(any(), any(), any(), any()) }
    }

    @Test
    fun `고른 커밋이 환경 브랜치에 없으면 400 VALIDATION_FAILED이고 배포를 만들지 않는다`() {
        every { githubConnectionQueryService.isCommitOnBranch(CONNECTION_ID, app.owner, REPO, "main", OLD_SHA) } returns false

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, production.id, OLD_SHA, USER_ID) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        assertEquals("commit", fieldOf(error))
        verify(exactly = 0) { deploymentRepository.save(any()) }
    }

    @Test
    fun `GitHub 호출은 저장 트랜잭션 밖에서 하고 저장과 작업 등록만 한 트랜잭션으로 묶는다`() {
        every { githubConnectionQueryService.findBranchHead(CONNECTION_ID, app.owner, REPO, "main") } answers {
            verify(exactly = 0) { transactionManager.getTransaction(any()) }
            HEAD_SHA
        }

        service.deploy(app, githubService, production.id, null, USER_ID)

        verifyOrder {
            githubConnectionQueryService.findBranchHead(CONNECTION_ID, app.owner, REPO, "main")
            transactionManager.getTransaction(any())
            deploymentRepository.save(any())
            operationService.register(OperationType.DEPLOYMENT_CREATE, app, any<Deployment>(), USER_ID)
            transactionManager.commit(any())
        }
    }

    @Test
    fun `환경에 브랜치가 없으면 409 ENV_BRANCH_NOT_SET이다`() {
        val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        val environment = app.environments.single()
        val githubService = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Github(CONNECTION_ID, REPO))
        every { cellQueryService.loadEnvironment(app, environment.id) } returns environment
        every { cellQueryService.loadCell(githubService, environment) } returns AppCell.of(githubService, environment)

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, environment.id, null, USER_ID) }

        assertEquals(ErrorCode.ENV_BRANCH_NOT_SET, error.errorCode)
        assertEquals(mapOf("env_id" to environment.id), error.details)
    }

    @Test
    fun `GitHub에서 환경 브랜치를 찾지 못하면 409 ENV_BRANCH_NOT_SET이다`() {
        every { githubConnectionQueryService.findBranchHead(CONNECTION_ID, app.owner, REPO, "main") } returns null

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, production.id, null, USER_ID) }

        assertEquals(ErrorCode.ENV_BRANCH_NOT_SET, error.errorCode)
        assertEquals(mapOf("env_id" to production.id), error.details)
    }

    @Test
    fun `커밋을 골라도 환경 브랜치가 GitHub에 없으면 409 ENV_BRANCH_NOT_SET이다`() {
        every { githubConnectionQueryService.isCommitOnBranch(CONNECTION_ID, app.owner, REPO, "main", OLD_SHA) } returns false
        every { githubConnectionQueryService.findBranchHead(CONNECTION_ID, app.owner, REPO, "main") } returns null

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, production.id, OLD_SHA, USER_ID) }

        assertEquals(ErrorCode.ENV_BRANCH_NOT_SET, error.errorCode)
        verify(exactly = 0) { deploymentRepository.save(any()) }
    }

    @Test
    fun `이미지 소스는 서비스의 이미지로 배포한다`() {
        service.deploy(app, imageService, production.id, null, USER_ID)

        assertEquals(IMAGE, saved.captured.image)
        assertNull(saved.captured.commitSha)
        verify(exactly = 0) { githubConnectionQueryService.findBranchHead(any(), any(), any(), any()) }
    }

    @Test
    fun `이미지 소스에 커밋을 고르면 400 VALIDATION_FAILED다`() {
        val error = assertThrows<BusinessException> { service.deploy(app, imageService, production.id, OLD_SHA, USER_ID) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        assertEquals("commit", fieldOf(error))
    }

    @Test
    fun `압축 파일 소스는 409 SOURCE_TYPE_MISMATCH다`() {
        val error = assertThrows<BusinessException> { service.deploy(app, archiveService, production.id, null, USER_ID) }

        assertEquals(ErrorCode.SOURCE_TYPE_MISMATCH, error.errorCode)
        assertEquals(mapOf("expected" to listOf("github", "image"), "actual" to "archive"), error.details)
    }

    @Test
    fun `만료로 정지된 앱은 409 APP_SUSPENDED이고 GitHub를 부르지 않는다`() {
        app.suspend()

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, production.id, null, USER_ID) }

        assertEquals(ErrorCode.APP_SUSPENDED, error.errorCode)
        verify(exactly = 0) { githubConnectionQueryService.findBranchHead(any(), any(), any(), any()) }
        verify(exactly = 0) { deploymentRepository.save(any()) }
    }

    @Test
    fun `삭제 중인 앱은 409 CONFLICT다`() {
        app.beginDeletion()

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, production.id, null, USER_ID) }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
    }

    @Test
    fun `같은 칸에 queued 배포가 있어도 새 배포를 더한다`() {
        val first = service.deploy(app, githubService, production.id, null, USER_ID)
        val second = service.deploy(app, githubService, production.id, null, USER_ID)

        assertEquals("queued", second.resource.status)
        assertNotEquals(first.resource.id, second.resource.id)
        verify(exactly = 2) { deploymentRepository.save(any()) }
    }

    @Test
    fun `다른 앱의 환경이면 칸 조회의 404를 그대로 돌려준다`() {
        every { cellQueryService.loadEnvironment(app, OTHER_ENV_ID) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        val error = assertThrows<BusinessException> { service.deploy(app, githubService, OTHER_ENV_ID, null, USER_ID) }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, error.errorCode)
    }

    private fun fieldOf(error: BusinessException): String? = ((error.details?.get("fields") as List<*>).single() as FieldErrorDetail).field

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val OTHER_ENV_ID = "env-9z9z9z9z"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val CONNECTION_ID = "ghc-6b1n5m9k2p4q"
        const val REPO = "example/repo"
        const val IMAGE = "registry.example.com/team/web:1.0"
        const val HEAD_SHA = "3f2a9c1e7b4d6a8f0e2c4b6d8a0f1e3c5b7d9a1f"
        const val OLD_SHA = "1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d"
    }
}
