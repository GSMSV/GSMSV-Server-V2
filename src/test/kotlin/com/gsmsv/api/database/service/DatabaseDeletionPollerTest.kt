package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.operation.config.OperationProperties
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class DatabaseDeletionPollerTest {
    private val operations = mockk<OperationService>(relaxed = true)
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<DatabaseResourceReader>()
    private val deletionService = mockk<DatabaseDeletionService>(relaxed = true)
    private val jdbc = mockk<JdbcTemplate>()
    private val poller =
        DatabaseDeletionPoller(
            operations,
            loader,
            reader,
            deletionService,
            OperationProperties(localTimeout = TIMEOUT),
            jdbc,
            mockk<PlatformTransactionManager>(relaxed = true),
            Clock.fixed(NOW, ZoneOffset.UTC),
        )
    private val database =
        Database.create(DB_ID, "주문 DB", Owner.User(ME), DatabaseEngine.MYSQL, ME, Instant.parse("2027-01-01T00:00:00Z"))
    private val operation = Operation(OPERATION_ID, OperationType.DATABASE_DELETE, GRN, database.owner, ME, NOW)

    @Test
    fun `대기 중인 DB 삭제 작업은 SYSTEM으로 로더를 지나 DB를 지운 뒤 완료한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.DATABASE_DELETE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns database

        poller.poll()

        verifyOrder {
            deletionService.finishDeletion(database)
            operations.completeLocal(OPERATION_ID)
        }
    }

    @Test
    fun `삭제가 실패하면 완료하지 않고 다음 실행에서 다시 한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.DATABASE_DELETE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns database
        every { deletionService.finishDeletion(database) } throws IllegalStateException("실패") andThen Unit

        poller.poll()
        verify(exactly = 0) { operations.completeLocal(OPERATION_ID) }
        poller.poll()
        verify(exactly = 1) { operations.completeLocal(OPERATION_ID) }
    }

    @Test
    fun `다른 인스턴스가 잠금을 잡고 있으면 지우지 않는다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns false

        poller.poll()

        verify(exactly = 0) { operations.pendingLocal(any()) }
        verify(exactly = 0) { deletionService.finishDeletion(any()) }
    }

    @Test
    fun `한도 시간 안에서 실패하면 마무리하지 않고 다시 시도한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.DATABASE_DELETE) } returns listOf(startedAt(NOW.minus(TIMEOUT).plusSeconds(1)))
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns database
        every { deletionService.finishDeletion(database) } throws IllegalStateException("실패")

        poller.poll()

        verify(exactly = 0) { operations.failLocal(any(), any()) }
    }

    @Test
    fun `등록 뒤 한도 시간이 지나도 실패하면 다시 시도할 수 있는 실패로 마무리한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.DATABASE_DELETE) } returns listOf(startedAt(NOW.minus(TIMEOUT)))
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns database
        every { deletionService.finishDeletion(database) } throws IllegalStateException("실패")

        poller.poll()

        verify { operations.failLocal(OPERATION_ID, match { it.retryable }) }
        verify(exactly = 0) { operations.completeLocal(any()) }
    }

    @Test
    fun `로더가 대상을 돌려주지 않으면 한도 시간 전이어도 바로 실패로 마무리한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.DATABASE_DELETE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        poller.poll()

        verify { operations.failLocal(OPERATION_ID, match { !it.retryable }) }
        verify(exactly = 0) { deletionService.finishDeletion(any()) }
    }

    private fun startedAt(at: Instant) = Operation(OPERATION_ID, OperationType.DATABASE_DELETE, GRN, database.owner, ME, at)

    private companion object {
        val NOW: Instant = Instant.parse("2026-12-03T09:00:00Z")
        val TIMEOUT: Duration = Duration.ofMinutes(10)
        const val ME = "user-a1b2c3d4e5f6"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val GRN = "grn:$ME:$DB_ID"
    }
}
