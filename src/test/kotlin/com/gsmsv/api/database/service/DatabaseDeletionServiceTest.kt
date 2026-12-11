package com.gsmsv.api.database.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.FakeDatabaseProvisioner
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseQuotaLock
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DatabaseDeletionServiceTest {
    private val repository = mockk<DatabaseRepository>()
    private val quotaLock = mockk<DatabaseQuotaLock>(relaxed = true)
    private val operationService = mockk<OperationService>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val notificationSender = mockk<NotificationSender>(relaxed = true)
    private val provisioner = FakeDatabaseProvisioner()
    private val now = Instant.parse("2026-11-14T09:00:00Z")
    private val actor = UserActor(ME)

    init {
        every { repository.saveAndFlush(any()) } answers { firstArg() }
        every { operationService.register(OperationType.DATABASE_DELETE, any(), ME) } answers {
            Operation(OPERATION_ID, OperationType.DATABASE_DELETE, GRN, Owner.Team(TEAM), ME, now)
        }
    }

    @Test
    fun `확인 이름이 같으면 삭제 중으로 바꾸고 db_delete 작업과 감사 로그를 남긴다`() {
        val database = activeDatabase()

        val response = service().beginDeletion(actor, database, ENCODED_NAME, ME)

        assertEquals(DatabaseStatus.DELETING, database.status)
        assertEquals(OPERATION_ID, response.operation.id)
        assertEquals("db.delete", response.operation.type)
        assertEquals(GRN, response.resource.grn)
        assertEquals("deleting", response.resource.status)
        verify { repository.saveAndFlush(database) }
        verify { auditRecorder.record(actor, AuditEventType.DATABASE_DELETE, GRN, mapOf("operation_id" to OPERATION_ID)) }
    }

    @Test
    fun `확인 헤더가 없으면 400 VALIDATION_FAILED, 다르면 400 CONFIRMATION_MISMATCH이고 바꾸지 않는다`() {
        val database = activeDatabase()

        val missing = assertFailsWith<BusinessException> { service().beginDeletion(actor, database, null, ME) }
        val mismatch = assertFailsWith<BusinessException> { service().beginDeletion(actor, database, "다른 이름", ME) }
        // 앞뒤 공백·대소문자를 봐주지 않는다
        val padded = assertFailsWith<BusinessException> { service().beginDeletion(actor, database, "%20$ENCODED_NAME", ME) }

        assertEquals(ErrorCode.VALIDATION_FAILED, missing.errorCode)
        assertEquals(ErrorCode.CONFIRMATION_MISMATCH, mismatch.errorCode)
        assertEquals(ErrorCode.CONFIRMATION_MISMATCH, padded.errorCode)
        assertEquals(DatabaseStatus.ACTIVE, database.status)
        verify(exactly = 0) { operationService.register(any(), any(), any()) }
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `정지된 DB와 만들지 못한 DB도 지울 수 있다`() {
        val suspended = activeDatabase().apply { suspend() }
        val failed = creatingDatabase().apply { markFailed() }

        for (database in listOf(suspended, failed)) {
            service().beginDeletion(actor, database, ENCODED_NAME, ME)
            assertEquals(DatabaseStatus.DELETING, database.status)
        }
    }

    @Test
    fun `만드는 중이거나 삭제 작업이 진행 중인 DB는 409 CONFLICT이다`() {
        val creating = creatingDatabase()
        val deleting = activeDatabase().apply { startDeleting() }
        every { operationService.hasUnfinished(deleting, setOf(OperationType.DATABASE_DELETE)) } returns true

        for (database in listOf(creating, deleting)) {
            val error = assertFailsWith<BusinessException> { service().beginDeletion(actor, database, ENCODED_NAME, ME) }
            assertEquals(ErrorCode.CONFLICT, error.errorCode)
        }
        verify(exactly = 0) { operationService.register(any(), any(), any()) }
    }

    @Test
    fun `지난 삭제가 실패해 삭제 중에 남은 DB는 소유자 잠금을 잡고 다시 지운다`() {
        val deleting = activeDatabase().apply { startDeleting() }
        every { operationService.hasUnfinished(deleting, setOf(OperationType.DATABASE_DELETE)) } returns false

        val response = service().beginDeletion(actor, deleting, ENCODED_NAME, ME)

        assertEquals(OPERATION_ID, response.operation.id)
        assertEquals(DatabaseStatus.DELETING, deleting.status)
        verifyOrder {
            quotaLock.lock(Database.OwnerType.TEAM, TEAM)
            operationService.hasUnfinished(deleting, setOf(OperationType.DATABASE_DELETE))
            operationService.register(OperationType.DATABASE_DELETE, deleting, ME)
        }
    }

    @Test
    fun `작업을 마치면 공유 DB 서버에서 database와 계정을 지우고 삭제 표시를 남기고 알린다`() {
        provisioner.create(DB_ID, PASSWORD, 10)
        val database = activeDatabase().apply { startDeleting() }

        service().finishDeletion(database)

        assertNull(provisioner.account(DB_ID))
        assertEquals(DatabaseStatus.DELETED, database.status)
        assertEquals(now, database.deletedAt)
        verify { repository.saveAndFlush(database) }
        verify {
            notificationSender.send(
                Owner.Team(TEAM),
                match { it.category == NotificationCategory.DELETED && it.resource?.grn == GRN },
            )
        }
    }

    @Test
    fun `공유 DB 서버 연결이 없으면 삭제를 시작하지 않는다`() {
        val database = activeDatabase()

        assertFailsWith<IllegalStateException> { service(provisionerAvailable = false).beginDeletion(actor, database, ENCODED_NAME, ME) }

        assertEquals(DatabaseStatus.ACTIVE, database.status)
        verify(exactly = 0) { operationService.register(any(), any(), any()) }
    }

    @Test
    fun `알림과 삭제 표시를 내보낸 뒤 마지막에 공유 DB 서버에서 지운다`() {
        val provisioner = mockk<SharedDatabaseProvisioner>(relaxed = true)
        val database = activeDatabase().apply { startDeleting() }

        service(provisioner = provisioner).finishDeletion(database)

        verifyOrder {
            notificationSender.send(any(), any())
            repository.saveAndFlush(database)
            provisioner.drop(DB_ID)
        }
    }

    @Test
    fun `공유 DB 서버 연결이 없으면 실패하고 알리지 않는다`() {
        val database = activeDatabase().apply { startDeleting() }

        assertFailsWith<IllegalStateException> { service(provisionerAvailable = false).finishDeletion(database) }

        verify(exactly = 0) { notificationSender.send(any(), any()) }
    }

    private fun service(
        provisionerAvailable: Boolean = true,
        provisioner: SharedDatabaseProvisioner = this.provisioner,
    ) = DatabaseDeletionService(
        repository,
        quotaLock,
        operationService,
        auditRecorder,
        notificationSender,
        mockk<ObjectProvider<SharedDatabaseProvisioner>>().also {
            every { it.ifAvailable } returns if (provisionerAvailable) provisioner else null
        },
        Clock.fixed(now, ZoneOffset.UTC),
    )

    private fun creatingDatabase() = Database.create(DB_ID, NAME, Owner.Team(TEAM), DatabaseEngine.MYSQL, ME, now.plusSeconds(30 * DAY))

    private fun activeDatabase() = creatingDatabase().apply { markActive() }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val TEAM = "team-4p8w2k9m1xza"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val GRN = "grn:$TEAM:$DB_ID"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val NAME = "주문 DB"

        // "주문 DB"를 퍼센트 인코딩한 값
        const val ENCODED_NAME = "%EC%A3%BC%EB%AC%B8%20DB"
        const val PASSWORD = "Abcdefghijklmnopqrstuvwx1234"
        const val DAY = 24L * 3600
    }
}
