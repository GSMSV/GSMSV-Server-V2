package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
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
import java.time.Instant

class DatabaseDeleteCompletionHandlerTest {
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<DatabaseResourceReader>()
    private val notifications = mockk<NotificationSender>(relaxed = true)
    private val handler = DatabaseDeleteCompletionHandler(loader, reader, notifications)
    private val database =
        Database.create(DB_ID, "주문 DB", Owner.Team(TEAM), DatabaseEngine.MYSQL, ME, Instant.parse("2027-01-01T00:00:00Z"))

    @Test
    fun `삭제가 실패로 끝나면 DB를 삭제 중에 두고 소유자에게 실패를 알린다`() {
        database.markActive()
        database.startDeleting()
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns database

        handler.onFinished(finished(OperationStatus.FAILED))

        verify {
            notifications.send(
                Owner.Team(TEAM),
                match { it.category == NotificationCategory.RESOURCE_FAILED && it.resource?.grn == GRN },
            )
        }
    }

    @Test
    fun `삭제가 성공하면 알리지 않는다`() {
        handler.onFinished(finished(OperationStatus.SUCCEEDED))

        verify(exactly = 0) { loader.load(any(), any(), any(), any<DatabaseResourceReader>()) }
        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    @Test
    fun `대상 DB를 찾지 못하면 알리지 않는다`() {
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        handler.onFinished(finished(OperationStatus.FAILED))

        verify(exactly = 0) { notifications.send(any(), any()) }
    }

    private fun finished(status: OperationStatus): Operation {
        val operation = Operation(OPERATION_ID, OperationType.DATABASE_DELETE, GRN, Owner.Team(TEAM), ME, NOW)
        val error = if (status == OperationStatus.FAILED) OperationError("OPERATION_FAILED", "실패", retryable = true) else null
        operation.report(status, OperationStage.RUNNING, 0, error, NOW)
        return operation
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val TEAM = "team-4p8w2k9m1xza"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val GRN = "grn:$TEAM:$DB_ID"
        val NOW: Instant = Instant.parse("2026-12-03T09:00:00Z")
    }
}
