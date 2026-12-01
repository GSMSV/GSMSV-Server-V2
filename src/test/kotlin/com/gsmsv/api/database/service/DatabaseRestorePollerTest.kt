package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.database.domain.DatabaseBackupKind
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import java.time.Instant

class DatabaseRestorePollerTest {
    private val operations = mockk<OperationService>()
    private val loader = mockk<ServiceResourceLoader>()
    private val subResourceLoader = mockk<SubResourceLoader>()
    private val reader = mockk<DatabaseResourceReader>()
    private val backupReader = mockk<DatabaseBackupResourceReader>()
    private val restoreService = mockk<DatabaseRestoreService>(relaxed = true)
    private val backupService = mockk<DatabaseBackupService>(relaxed = true)
    private val backupServiceProvider = mockk<ObjectProvider<DatabaseBackupService>>()
    private val jdbc = mockk<JdbcTemplate>()
    private val poller =
        DatabaseRestorePoller(
            operations,
            loader,
            subResourceLoader,
            reader,
            backupReader,
            restoreService,
            backupServiceProvider,
            jdbc,
            mockk<PlatformTransactionManager>(relaxed = true),
        )
    private val database =
        Database
            .create(DB_ID, "주문 DB", Owner.User(ME), DatabaseEngine.MYSQL, ME, Instant.parse("2027-01-01T00:00:00Z"))
            .apply {
                markActive()
                startRestoring(PRE_RESTORE_ID)
            }
    private val backup =
        DatabaseBackup(BACKUP_ID, DB_ID, DatabaseBackupKind.DAILY, 1, "k", Instant.now(), Instant.now().plusSeconds(3600))
    private val operation = Operation(OPERATION_ID, OperationType.BACKUP_RESTORE, "$GRN/$BACKUP_ID", database.owner, ME, Instant.now())

    init {
        every { backupServiceProvider.ifAvailable } returns backupService
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.BACKUP_RESTORE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.RESTORE_BACKUP, reader) } returns database
        every {
            subResourceLoader.load(SystemActor, "$GRN/$BACKUP_ID", Action.RESTORE_BACKUP, reader, backupReader)
        } returns LoadedSubResource(database, backup)
    }

    @Test
    fun `복원 직전 백업을 남긴 뒤 덮어쓰고 성공으로 마무리한다`() {
        poller.poll()

        verifyOrder {
            backupService.createPreRestoreBackup(database, PRE_RESTORE_ID)
            backupService.restore(backup)
            restoreService.finishRestore(database, OPERATION_ID, null)
        }
    }

    @Test
    fun `복원 직전 백업이 실패하면 덮어쓰지 않고 실패로 마무리한다`() {
        every { backupService.createPreRestoreBackup(database, PRE_RESTORE_ID) } throws IllegalStateException("덤프 실패")

        poller.poll()

        verify(exactly = 0) { backupService.restore(any()) }
        verify { restoreService.finishRestore(database, OPERATION_ID, DatabaseRestoreService.PRE_RESTORE_FAILED) }
    }

    @Test
    fun `덮어쓰기가 실패하면 실패로 마무리한다`() {
        every { backupService.restore(backup) } throws IllegalStateException("mysql 실패")

        poller.poll()

        verify { restoreService.finishRestore(database, OPERATION_ID, DatabaseRestoreService.OVERWRITE_FAILED) }
    }

    @Test
    fun `요청 뒤 백업이 정리됐으면 덮어쓰지 않고 실패로 마무리한다`() {
        every {
            subResourceLoader.load(SystemActor, "$GRN/$BACKUP_ID", Action.RESTORE_BACKUP, reader, backupReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        poller.poll()

        verify(exactly = 0) { backupService.createPreRestoreBackup(any(), any()) }
        verify(exactly = 0) { backupService.restore(any()) }
        verify { restoreService.finishRestore(database, OPERATION_ID, any()) }
    }

    @Test
    fun `다른 인스턴스가 잠금을 잡고 있으면 복원하지 않는다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns false

        poller.poll()

        verify(exactly = 0) { operations.pendingLocal(any()) }
    }

    @Test
    fun `백업 기능이 꺼져 있으면 아무것도 하지 않는다`() {
        every { backupServiceProvider.ifAvailable } returns null

        poller.poll()

        verify(exactly = 0) { operations.pendingLocal(any()) }
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val GRN = "grn:$ME:$DB_ID"
        const val BACKUP_ID = "backup-3x7q9m4k"
        const val PRE_RESTORE_ID = "backup-pre12345"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
    }
}
