package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.repository.AppResourceReader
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
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class AppDeletionPollerTest {
    private val operations = mockk<OperationService>(relaxed = true)
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<AppResourceReader>()
    private val commands = mockk<AppCommandService>(relaxed = true)
    private val jdbc = mockk<JdbcTemplate>()
    private val poller =
        AppDeletionPoller(
            operations,
            loader,
            reader,
            commands,
            OperationProperties(localTimeout = TIMEOUT),
            jdbc,
            mockk<PlatformTransactionManager>(relaxed = true),
            Clock.fixed(NOW, ZoneOffset.UTC),
        )
    private val app = App(APP_ID, "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val operation = Operation(OPERATION_ID, OperationType.APP_DELETE, GRN, app.owner, USER_ID, NOW)

    @Test
    fun `대기 중인 앱 삭제 작업은 앱을 지운 뒤 완료한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.APP_DELETE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns app

        poller.poll()

        io.mockk.verifyOrder {
            commands.finishDeletion(app)
            operations.completeLocal(OPERATION_ID)
        }
    }

    @Test
    fun `삭제가 실패하면 완료하지 않고 다음 실행에서 재시도한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.APP_DELETE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns app
        every { commands.finishDeletion(app) } throws IllegalStateException("실패") andThen Unit

        poller.poll()
        verify(exactly = 0) { operations.completeLocal(OPERATION_ID) }
        poller.poll()
        verify(exactly = 1) { operations.completeLocal(OPERATION_ID) }
    }

    @Test
    fun `다른 인스턴스가 잠금을 얻으면 삭제하지 않는다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns false

        poller.poll()

        verify(exactly = 0) { operations.pendingLocal(any()) }
        verify(exactly = 0) { commands.finishDeletion(any()) }
    }

    @Test
    fun `한도 시간 안에서 실패하면 마무리하지 않고 다시 시도한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.APP_DELETE) } returns listOf(startedAt(NOW.minus(TIMEOUT).plusSeconds(1)))
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns app
        every { commands.finishDeletion(app) } throws IllegalStateException("실패")

        poller.poll()

        verify(exactly = 0) { operations.failLocal(any(), any()) }
    }

    @Test
    fun `등록 뒤 한도 시간이 지나도 실패하면 다시 시도할 수 있는 실패로 마무리한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.APP_DELETE) } returns listOf(startedAt(NOW.minus(TIMEOUT)))
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } returns app
        every { commands.finishDeletion(app) } throws IllegalStateException("실패")

        poller.poll()

        verify { operations.failLocal(OPERATION_ID, match { it.retryable }) }
        verify(exactly = 0) { operations.completeLocal(any()) }
    }

    @Test
    fun `로더가 대상을 돌려주지 않으면 한도 시간 전이어도 바로 실패로 마무리한다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.APP_DELETE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.DELETE, reader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        poller.poll()

        verify { operations.failLocal(OPERATION_ID, match { !it.retryable }) }
        verify(exactly = 0) { commands.finishDeletion(any()) }
    }

    private fun startedAt(at: Instant) = Operation(OPERATION_ID, OperationType.APP_DELETE, GRN, app.owner, USER_ID, at)

    private companion object {
        val NOW: Instant = Instant.parse("2026-12-03T09:00:00Z")
        val TIMEOUT: Duration = Duration.ofMinutes(10)
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val GRN = "grn:$USER_ID:$APP_ID"
    }
}
