package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.CellDetailResponse
import com.gsmsv.api.app.dto.UpdateCellRequest
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppQuotaLock
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.service.DatabaseManageService
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.json.Patchable
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppCellCommandServiceTest {
    private val queryService = mockk<AppCellQueryService>()
    private val cellRepository = mockk<AppCellRepository>()
    private val quotaLock = mockk<AppQuotaLock>(relaxed = true)
    private val quotaService = mockk<AppQuotaService>()
    private val databaseManageService = mockk<DatabaseManageService>()
    private val permissionsResolver = mockk<PermissionsResolver>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val service =
        AppCellCommandService(
            queryService,
            cellRepository,
            quotaLock,
            quotaService,
            databaseManageService,
            permissionsResolver,
            auditRecorder,
        )

    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val production = app.environments.single()
    private val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
    private val worker = AppService(WORKER_ID, app, "워커", AppServiceType.WORKER, AppServiceSource.Archive)

    init {
        every { queryService.loadEnvironment(app, production.id) } returns production
        every { cellRepository.saveAndFlush(any()) } answers { firstArg() }
        every { queryService.toResponse(any(), any(), any()) } returns mockk<CellDetailResponse>()
        every { permissionsResolver.resolve(any(), any<App>(), any()) } returns mapOf("view" to true, "update" to true)
    }

    private fun cellOf(appService: AppService): AppCell {
        val cell = AppCell.of(appService, production)
        every { cellRepository.findForUpdate(AppCellId(appService.id, production.id)) } returns cell
        return cell
    }

    @Test
    fun `메모리만 바꾸면 재시작이 필요하다`() {
        val cell = cellOf(web)
        every { quotaService.personalUsage(USER_ID) } returns usage(memoryUsedMib = 512)

        val response = service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(memoryMb = 768))

        assertEquals(768, cell.memoryMb)
        assertTrue(response.restartRequired)
    }

    @Test
    fun `CPU만 바꾸면 메모리 한도는 검사하지 않는다`() {
        val cell = cellOf(web)

        val response = service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(cpu = 0.8))

        assertEquals(0.8, cell.cpu)
        assertTrue(response.restartRequired)
        verify(exactly = 0) { quotaService.personalUsage(any()) }
    }

    @Test
    fun `web 서비스의 상시 실행을 켤 수 있다`() {
        val cell = cellOf(web)
        every { quotaService.personalUsage(USER_ID) } returns usage(alwaysOnUsed = 0, alwaysOnLimit = 1)

        service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(alwaysOn = true))

        assertTrue(cell.alwaysOn)
    }

    @Test
    fun `worker 서비스의 상시 실행은 바꿀 수 없다`() {
        cellOf(worker)

        val error =
            assertThrows<BusinessException> {
                service.update(UserActor(USER_ID), app, worker, production.id, UpdateCellRequest(alwaysOn = true))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        verify(exactly = 0) { cellRepository.findForUpdate(any()) }
        verify(exactly = 0) { quotaLock.lock(any(), any()) }
    }

    @Test
    fun `메모리 한도를 넘으면 QUOTA_EXCEEDED다`() {
        cellOf(web)
        every { quotaService.personalUsage(USER_ID) } returns usage(memoryUsedMib = 512, memoryLimitMib = 600)

        val error =
            assertThrows<BusinessException> {
                service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(memoryMb = 1024))
            }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
    }

    @Test
    fun `상시 실행 한도를 넘으면 QUOTA_EXCEEDED다`() {
        cellOf(web)
        every { quotaService.personalUsage(USER_ID) } returns usage(alwaysOnUsed = 1, alwaysOnLimit = 1)

        val error =
            assertThrows<BusinessException> {
                service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(alwaysOn = true))
            }

        assertEquals(ErrorCode.QUOTA_EXCEEDED, error.errorCode)
    }

    @Test
    fun `DB를 연결하면 소유자로 다시 확인한다`() {
        val cell = cellOf(web)
        val database = mockk<Database>()
        every { database.id } returns DATABASE_ID
        every { databaseManageService.findForOwner(DATABASE_GRN, app.owner) } returns database

        service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(databaseGrn = Patchable.of(DATABASE_GRN)))

        assertEquals(DATABASE_ID, cell.databaseId)
        verify { databaseManageService.findForOwner(DATABASE_GRN, app.owner) }
        verify {
            auditRecorder.record(
                UserActor(USER_ID),
                AuditEventType.APP_CELL_DATABASE_CONNECTION_CHANGE,
                any(),
                mapOf("action" to "connected"),
            )
        }
    }

    @Test
    fun `DB 연결을 해제한다`() {
        val cell = cellOf(web).apply { connectDatabase(DATABASE_ID) }

        val response = service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(databaseGrn = Patchable.of(null)))

        assertNull(cell.databaseId)
        assertTrue(response.restartRequired)
        verify(exactly = 0) { databaseManageService.findForOwner(any(), any()) }
        verify {
            auditRecorder.record(
                UserActor(USER_ID),
                AuditEventType.APP_CELL_DATABASE_CONNECTION_CHANGE,
                any(),
                mapOf("action" to "disconnected"),
            )
        }
    }

    @Test
    fun `메모리 범위를 벗어나면 VALIDATION_FAILED다`() {
        val error =
            assertThrows<BusinessException> {
                service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(memoryMb = 2000))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        verify(exactly = 0) { cellRepository.findForUpdate(any()) }
    }

    @Test
    fun `CPU 범위를 벗어나면 VALIDATION_FAILED다`() {
        val error =
            assertThrows<BusinessException> {
                service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(cpu = 1.5))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    @Test
    fun `아무 필드도 보내지 않으면 VALIDATION_FAILED다`() {
        val error = assertThrows<BusinessException> { service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest()) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    @Test
    fun `칸이 없으면 404다`() {
        every { cellRepository.findForUpdate(AppCellId(web.id, production.id)) } returns null

        val error =
            assertThrows<BusinessException> {
                service.update(UserActor(USER_ID), app, web, production.id, UpdateCellRequest(cpu = 0.8))
            }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, error.errorCode)
    }

    private fun usage(
        memoryUsedMib: Long = 0,
        memoryLimitMib: Long = 2048,
        alwaysOnUsed: Long = 0,
        alwaysOnLimit: Long = 1,
    ) = AppQuotaUsage(
        countUsed = 1,
        countLimit = 2,
        memoryUsedMib = memoryUsedMib,
        memoryLimitMib = memoryLimitMib,
        alwaysOnUsed = alwaysOnUsed,
        alwaysOnLimit = alwaysOnLimit,
    )

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val WORKER_ID = "service-7c2o6n0l"
        const val DATABASE_ID = "db-k3m9x2p7q4ta"
        const val DATABASE_GRN = "grn:$USER_ID:$DATABASE_ID"
    }
}
