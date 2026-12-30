package com.gsmsv.api.app.service

import com.gsmsv.api.app.config.ArchiveDeploymentProperties
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.app.storage.ArchiveStorage
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockMultipartFile
import org.springframework.util.unit.DataSize
import java.time.Instant

class ArchiveDeploymentServiceTest {
    private val cellQueryService = mockk<AppCellQueryService>()
    private val deploymentRepository = mockk<DeploymentRepository>()
    private val operationService = mockk<OperationService>()
    private val storage = mockk<ArchiveStorage>(relaxed = true)
    private val properties = ArchiveDeploymentProperties(maxFileSize = DataSize.ofBytes(16))
    private val retentionService = mockk<DeploymentRetentionService>(relaxed = true)
    private val service =
        ArchiveDeploymentService(cellQueryService, deploymentRepository, operationService, storage, properties, retentionService)

    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val production = app.environments.single()
    private val archiveService = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)

    init {
        every { cellQueryService.loadEnvironment(app, production.id) } returns production
        every { cellQueryService.loadCell(any(), production) } answers { AppCell.of(firstArg(), production) }
        every { deploymentRepository.save(any()) } answers { firstArg() }
        every { operationService.register(OperationType.DEPLOYMENT_CREATE, app, any<Deployment>(), USER_ID) } answers {
            Operation(OPERATION_ID, OperationType.DEPLOYMENT_CREATE, "grn:$USER_ID:$APP_ID", app.owner, USER_ID, Instant.now())
        }
    }

    @Test
    fun `압축 파일을 저장하고 queued 배포 기록과 작업을 돌려준다`() {
        val saved = slot<Deployment>()
        every { deploymentRepository.save(capture(saved)) } answers { firstArg() }

        val response = service.deploy(app, archiveService, production.id, file("site.tar.gz"), USER_ID)

        val deployment = saved.captured
        IdParser.parseSubResourceId(deployment.id, SubResourceType.DEPLOYMENT)
        assertEquals("${deployment.id}.tar.gz", deployment.archiveKey)
        assertEquals(DeploymentTrigger.ARCHIVE, deployment.trigger)
        assertEquals(DeploymentStatus.QUEUED, deployment.status)
        assertEquals(SERVICE_ID, deployment.serviceId)
        assertEquals(production.id, deployment.environmentId)
        assertEquals("queued", response.resource.status)
        assertEquals("archive", response.resource.trigger)
        assertEquals("deployment.create", response.operation.type)
        verify { storage.write("${deployment.id}.tar.gz", any()) }
        verify { retentionService.trim(SERVICE_ID, production.id) }
    }

    @Test
    fun `확장자는 대소문자를 가리지 않는다`() {
        val response = service.deploy(app, archiveService, production.id, file("SITE.ZIP"), USER_ID)

        verify { storage.write("${response.resource.id}.zip", any()) }
    }

    @Test
    fun `GitHub·이미지 소스 서비스면 409 SOURCE_TYPE_MISMATCH이고 파일을 저장하지 않는다`() {
        val github = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Github("ghc-4p8w2k9m1xza", "owner/repo"))

        val image = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Image("nginx:1.27"))

        listOf(github to "github", image to "image").forEach { (target, actual) ->
            val error = assertThrows<BusinessException> { service.deploy(app, target, production.id, file("site.zip"), USER_ID) }
            assertEquals(ErrorCode.SOURCE_TYPE_MISMATCH, error.errorCode)
            assertEquals(mapOf("expected" to listOf("archive"), "actual" to actual), error.details)
        }
        verify(exactly = 0) { storage.write(any(), any()) }
    }

    @Test
    fun `삭제 중인 서비스면 409 CONFLICT다`() {
        archiveService.beginDeletion()

        assertErrorCode(ErrorCode.CONFLICT) { service.deploy(app, archiveService, production.id, file("site.zip"), USER_ID) }
    }

    @Test
    fun `file 파트가 없으면 400 VALIDATION_FAILED다`() {
        assertErrorCode(ErrorCode.VALIDATION_FAILED) { service.deploy(app, archiveService, production.id, null, USER_ID) }
    }

    @Test
    fun `zip·tar·gz가 아닌 확장자면 400 VALIDATION_FAILED다`() {
        for (name in listOf("site.tar", "site.gz", "site.rar", ".zip", null)) {
            assertErrorCode(ErrorCode.VALIDATION_FAILED) { service.deploy(app, archiveService, production.id, file(name), USER_ID) }
        }
        verify(exactly = 0) { storage.write(any(), any()) }
    }

    @Test
    fun `빈 파일이면 400 VALIDATION_FAILED다`() {
        val empty = MockMultipartFile("file", "site.zip", null, ByteArray(0))

        assertErrorCode(ErrorCode.VALIDATION_FAILED) { service.deploy(app, archiveService, production.id, empty, USER_ID) }
    }

    @Test
    fun `최대 크기를 넘으면 413 PAYLOAD_TOO_LARGE이고 파일을 저장하지 않는다`() {
        val large = MockMultipartFile("file", "site.zip", null, ByteArray(17))

        assertErrorCode(ErrorCode.PAYLOAD_TOO_LARGE) { service.deploy(app, archiveService, production.id, large, USER_ID) }
        verify(exactly = 0) { storage.write(any(), any()) }
    }

    @Test
    fun `다른 앱의 환경이면 로더 밖 검사의 404를 그대로 돌려준다`() {
        every { cellQueryService.loadEnvironment(app, OTHER_ENV_ID) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        assertErrorCode(ErrorCode.RESOURCE_NOT_FOUND) { service.deploy(app, archiveService, OTHER_ENV_ID, file("site.zip"), USER_ID) }
        verify(exactly = 0) { storage.write(any(), any()) }
    }

    @Test
    fun `기록 저장에 실패하면 저장한 파일을 지운다`() {
        val key = slot<String>()
        every { storage.write(capture(key), any()) } returns 4
        every { deploymentRepository.save(any()) } throws IllegalStateException("저장 실패")

        assertThrows<IllegalStateException> { service.deploy(app, archiveService, production.id, file("site.zip"), USER_ID) }
        verify { storage.delete(key.captured) }
    }

    private fun file(name: String?) = MockMultipartFile("file", name, null, "PK\u0003\u0004".toByteArray())

    private fun assertErrorCode(
        expected: ErrorCode,
        block: () -> Unit,
    ) {
        val exception = assertThrows<BusinessException> { block() }
        assertEquals(expected, exception.errorCode)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val OTHER_ENV_ID = "env-9z8y7x6w"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
    }
}
