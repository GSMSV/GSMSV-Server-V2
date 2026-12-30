package com.gsmsv.api.database.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.database.domain.DatabaseBackupKind
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DatabaseRestoreServiceTest {
    private val now = Instant.parse("2026-11-14T09:00:00Z")
    private val repository = mockk<DatabaseRepository>()
    private val operationService = mockk<OperationService>(relaxed = true)
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val backupService = mockk<DatabaseBackupService>()
    private val backupServiceProvider = mockk<ObjectProvider<DatabaseBackupService>>()
    private val actor = UserActor(ME)

    init {
        every { repository.saveAndFlush(any()) } answers { firstArg() }
        every { backupServiceProvider.ifAvailable } returns backupService
        every { operationService.register(OperationType.BACKUP_RESTORE, any(), any(), ME) } answers {
            Operation(OPERATION_ID, OperationType.BACKUP_RESTORE, "$GRN/$BACKUP_ID", Owner.Team(TEAM), ME, now)
        }
    }

    @Test
    fun `확인 이름이 같으면 복원 중으로 바꾸고 backup_restore 작업과 복원 직전 백업 id를 돌려준다`() {
        val database = activeDatabase()
        val audit = slot<Map<String, String>>()
        every { auditRecorder.record(actor, AuditEventType.DATABASE_BACKUP_RESTORE, "$GRN/$BACKUP_ID", capture(audit)) } returns Unit

        val response = service().beginRestore(actor, LoadedSubResource(database, backup()), NAME, ME)

        assertEquals(DatabaseStatus.RESTORING, database.status)
        assertEquals(database.restorePreBackupId, response.preRestoreBackup.id)
        assertEquals(OPERATION_ID, response.operation.id)
        assertEquals("backup.restore", response.operation.type)
        assertEquals(GRN, response.resource.grn)
        assertEquals("restoring", response.resource.status)
        assertEquals(mapOf("operation_id" to OPERATION_ID, "pre_restore_backup_id" to response.preRestoreBackup.id), audit.captured)
        verify { repository.saveAndFlush(database) }
    }

    @Test
    fun `확인 이름이 다르면 400 CONFIRMATION_MISMATCH이고 바꾸지 않는다`() {
        val database = activeDatabase()

        // 앞뒤 공백을 봐주지 않는다
        val error =
            assertFailsWith<BusinessException> {
                service().beginRestore(actor, LoadedSubResource(database, backup()), " $NAME", ME)
            }

        assertEquals(ErrorCode.CONFIRMATION_MISMATCH, error.errorCode)
        assertEquals(DatabaseStatus.ACTIVE, database.status)
        verify(exactly = 0) { operationService.register(any(), any(), any(), any()) }
    }

    @Test
    fun `보관 기간이 지난 백업은 404다`() {
        val database = activeDatabase()
        val expired = backup(expiresAt = now)

        val error = assertFailsWith<BusinessException> { service().beginRestore(actor, LoadedSubResource(database, expired), NAME, ME) }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, error.errorCode)
        assertEquals(DatabaseStatus.ACTIVE, database.status)
    }

    @Test
    fun `사용 중이 아니거나 이미 복원 중인 DB는 409 CONFLICT다`() {
        val restoring = activeDatabase().apply { startRestoring(PRE_RESTORE_ID) }
        val suspended = activeDatabase().apply { suspend() }

        for (database in listOf(restoring, suspended)) {
            val error =
                assertFailsWith<BusinessException> {
                    service().beginRestore(actor, LoadedSubResource(database, backup()), NAME, ME)
                }
            assertEquals(ErrorCode.CONFLICT, error.errorCode)
        }
        verify(exactly = 0) { operationService.register(any(), any(), any(), any()) }
    }

    @Test
    fun `백업 기능이 꺼져 있으면 상태를 바꾸지 않고 실패한다`() {
        val database = activeDatabase()
        every { backupServiceProvider.ifAvailable } returns null

        assertFailsWith<IllegalStateException> { service().beginRestore(actor, LoadedSubResource(database, backup()), NAME, ME) }

        assertEquals(DatabaseStatus.ACTIVE, database.status)
    }

    @Test
    fun `복원을 마치면 성공·실패와 관계없이 사용 중으로 돌아가고 operation을 끝낸다`() {
        val database = activeDatabase().apply { startRestoring(PRE_RESTORE_ID) }

        service().finishRestore(database, OPERATION_ID, DatabaseRestoreService.OVERWRITE_FAILED)

        assertEquals(DatabaseStatus.ACTIVE, database.status)
        assertNull(database.restorePreBackupId)
        verify { repository.saveAndFlush(database) }
        verify { operationService.finishWithoutJob(OPERATION_ID, DatabaseRestoreService.OVERWRITE_FAILED) }
    }

    private fun service() =
        DatabaseRestoreService(repository, operationService, auditRecorder, backupServiceProvider, Clock.fixed(now, ZoneOffset.UTC))

    private fun activeDatabase() =
        Database
            .create(DB_ID, NAME, Owner.Team(TEAM), DatabaseEngine.MYSQL, ME, now.plusSeconds(30 * DAY))
            .apply { markActive() }

    private fun backup(expiresAt: Instant = now.plusSeconds(DAY)) =
        DatabaseBackup(BACKUP_ID, DB_ID, DatabaseBackupKind.DAILY, 10, "$BACKUP_ID.sql.gz", now.minusSeconds(DAY), expiresAt)

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val TEAM = "team-4p8w2k9m1xza"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val GRN = "grn:$TEAM:$DB_ID"
        const val BACKUP_ID = "backup-3x7q9m4k"
        const val PRE_RESTORE_ID = "backup-pre12345"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val NAME = "주문 DB"
        const val DAY = 24L * 3600
    }
}
