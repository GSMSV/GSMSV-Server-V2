package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationStage
import com.gsmsv.api.operation.domain.OperationStatus
import com.gsmsv.api.operation.domain.OperationType
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Instant
import kotlin.test.assertEquals

class DatabaseCreateCompletionHandlerTest {
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<DatabaseResourceReader>()
    private val repository = mockk<DatabaseRepository>()
    private val provisioner = mockk<SharedDatabaseProvisioner>(relaxed = true)
    private val provisionerProvider = mockk<ObjectProvider<SharedDatabaseProvisioner>>()
    private val notifications = mockk<NotificationSender>(relaxed = true)
    private val handler =
        DatabaseCreateCompletionHandler(
            loader,
            reader,
            repository,
            provisionerProvider,
            notifications,
            mockk<PlatformTransactionManager>(relaxed = true),
        )
    private val database =
        Database.create(DB_ID, "주문 DB", Owner.Team(TEAM), DatabaseEngine.MYSQL, ME, Instant.parse("2027-01-01T00:00:00Z"))

    init {
        every { loader.load(SystemActor, GRN, Action.VIEW, reader) } returns database
        every { repository.saveAndFlush(any<Database>()) } answers { firstArg() }
        every { provisionerProvider.ifAvailable } returns provisioner
    }

    @Test
    fun `성공한 작업이면 DB를 active로 바꾸고 소유자에게 알린다`() {
        handler.onFinished(finished(OperationStatus.SUCCEEDED, null))

        assertEquals(DatabaseStatus.ACTIVE, database.status)
        verify(exactly = 0) { provisioner.drop(any()) }
        verify { notifications.send(Owner.Team(TEAM), match { it.category == NotificationCategory.RESOURCE_CREATED }) }
    }

    @Test
    fun `실패한 작업이면 DB를 failed로 바꾸고 남은 database를 지운 뒤 알린다`() {
        handler.onFinished(finished(OperationStatus.FAILED, OperationError("OPERATION_INTERRUPTED", "끊김", retryable = true)))

        assertEquals(DatabaseStatus.FAILED, database.status)
        verify { provisioner.drop(DB_ID) }
        verify { notifications.send(Owner.Team(TEAM), match { it.category == NotificationCategory.RESOURCE_FAILED }) }
    }

    @Test
    fun `database를 지우지 못해도 실패 기록은 되돌리지 않는다`() {
        every { provisioner.drop(DB_ID) } throws IllegalStateException("연결 실패")

        handler.onFinished(finished(OperationStatus.FAILED, OperationError("OPERATION_FAILED", "실패", retryable = true)))

        assertEquals(DatabaseStatus.FAILED, database.status)
    }

    @Test
    fun `이미 creating이 아닌 DB는 건드리지 않는다`() {
        database.markActive()

        handler.onFinished(finished(OperationStatus.FAILED, OperationError("OPERATION_FAILED", "실패", retryable = true)))

        assertEquals(DatabaseStatus.ACTIVE, database.status)
        verify(exactly = 0) { provisioner.drop(any()) }
    }

    @Test
    fun `트랜잭션 안에서는 커밋된 뒤에 알리고 알림이 실패해도 결과는 그대로다`() {
        every { notifications.send(any(), any()) } throws IllegalStateException("알림 저장 실패")
        TransactionSynchronizationManager.initSynchronization()
        try {
            handler.onFinished(finished(OperationStatus.SUCCEEDED, null))

            verify(exactly = 0) { notifications.send(any(), any()) }
            assertEquals(DatabaseStatus.ACTIVE, database.status)
            TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }
            verify(exactly = 1) { notifications.send(Owner.Team(TEAM), any()) }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    @Test
    fun `대상 DB가 없으면 넘어간다`() {
        every { loader.load(SystemActor, GRN, Action.VIEW, reader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        handler.onFinished(finished(OperationStatus.SUCCEEDED, null))

        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    private fun finished(
        status: OperationStatus,
        error: OperationError?,
    ) = Operation(OPERATION_ID, OperationType.DATABASE_CREATE, GRN, Owner.Team(TEAM), ME, Instant.now()).apply {
        report(status, OperationStage.RUNNING, 0, error, Instant.now())
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val TEAM = "team-4p8w2k9m1xza"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val GRN = "grn:$TEAM:$DB_ID"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
    }
}
