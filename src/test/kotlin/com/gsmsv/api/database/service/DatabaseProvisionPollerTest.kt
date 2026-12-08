package com.gsmsv.api.database.service

import com.gsmsv.api.database.crypto.DatabasePasswordCipher
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationStage
import com.gsmsv.api.operation.domain.OperationStatus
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
import kotlin.test.assertEquals

class DatabaseProvisionPollerTest {
    private val operations = mockk<OperationService>(relaxed = true)
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<DatabaseResourceReader>()
    private val repository = mockk<DatabaseRepository>()
    private val cipher = mockk<DatabasePasswordCipher>()
    private val cipherProvider = mockk<ObjectProvider<DatabasePasswordCipher>>()
    private val provisioner = mockk<SharedDatabaseProvisioner>(relaxed = true)
    private val provisionerProvider = mockk<ObjectProvider<SharedDatabaseProvisioner>>()
    private val recoveryService = mockk<DeletedDatabaseRecoveryService>(relaxed = true)
    private val jdbc = mockk<JdbcTemplate>()
    private val poller =
        DatabaseProvisionPoller(
            operations,
            loader,
            reader,
            repository,
            cipherProvider,
            provisionerProvider,
            recoveryService,
            jdbc,
            mockk<PlatformTransactionManager>(relaxed = true),
        )
    private val database =
        Database.create(DB_ID, "주문 DB", Owner.User(ME), DatabaseEngine.MYSQL, ME, Instant.parse("2027-01-01T00:00:00Z"))
    private val operation = Operation(OPERATION_ID, OperationType.DATABASE_CREATE, GRN, database.owner, ME, Instant.now())

    init {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns true
        every { operations.pendingLocal(OperationType.DATABASE_CREATE) } returns listOf(operation)
        every { loader.load(SystemActor, GRN, Action.VIEW, reader) } returns database
        every { repository.saveAndFlush(any<Database>()) } answers { firstArg() }
        every { cipherProvider.ifAvailable } returns cipher
        every { cipher.encrypt(any()) } returns "encrypted"
        every { provisionerProvider.ifAvailable } returns provisioner
    }

    @Test
    fun `작업을 시작하고 공유 DB 서버에 만든 뒤 암호화한 비밀번호를 저장하고 성공으로 마무리한다`() {
        poller.poll()

        verifyOrder {
            operations.startLocal(OPERATION_ID)
            provisioner.create(DB_ID, any(), database.maxConnections)
            operations.finishWithoutJob(OPERATION_ID, null)
        }
        assertEquals("encrypted", database.passwordEncrypted)
    }

    @Test
    fun `database를 만든 뒤 성공을 기록하기 전에 되살리기 백업을 넣는다`() {
        poller.poll()

        verifyOrder {
            provisioner.create(DB_ID, any(), any())
            recoveryService.fillFromBackup(database)
            operations.finishWithoutJob(OPERATION_ID, null)
        }
    }

    @Test
    fun `되살리기 백업을 넣지 못하면 OPERATION_FAILED로 마무리해 완료 처리가 database를 지우게 한다`() {
        every { recoveryService.fillFromBackup(database) } throws IllegalStateException("mysql 실패")

        poller.poll()

        verify { operations.finishWithoutJob(OPERATION_ID, match { it.code == "OPERATION_FAILED" }) }
        verify(exactly = 0) { operations.finishWithoutJob(OPERATION_ID, null) }
    }

    @Test
    fun `공유 DB 서버에서 실패하면 OPERATION_FAILED로 마무리한다`() {
        every { provisioner.create(any(), any(), any()) } throws IllegalStateException("mysql 실패")

        poller.poll()

        verify { operations.finishWithoutJob(OPERATION_ID, match { it.code == "OPERATION_FAILED" && it.retryable }) }
    }

    @Test
    fun `성공을 기록하지 못해도 직접 지우지 않고 실패로 마무리해 완료 처리에 맡긴다`() {
        // 커밋은 됐는데 응답만 끊겼을 수 있다. 이미 끝난 operation이면 실패 기록은 아무 일도 하지 않는다
        every { operations.finishWithoutJob(OPERATION_ID, null) } throws IllegalStateException("기록 실패")

        poller.poll()

        verifyOrder {
            provisioner.create(DB_ID, any(), any())
            operations.finishWithoutJob(OPERATION_ID, match { it.code == "OPERATION_FAILED" })
        }
        verify(exactly = 0) { provisioner.drop(any()) }
    }

    @Test
    fun `폴링을 시작할 때 이미 running인 작업은 끊긴 것이라 다시 만들지 않고 OPERATION_INTERRUPTED로 마무리한다`() {
        operation.report(OperationStatus.RUNNING, OperationStage.RUNNING, 0, null, Instant.now())

        poller.poll()

        verify(exactly = 0) { provisioner.create(any(), any(), any()) }
        verify { operations.finishWithoutJob(OPERATION_ID, match { it.code == "OPERATION_INTERRUPTED" }) }
    }

    @Test
    fun `다른 인스턴스가 잠금을 잡고 있으면 만들지 않는다`() {
        every { jdbc.queryForObject(any<String>(), Boolean::class.java, any()) } returns false

        poller.poll()

        verify(exactly = 0) { operations.pendingLocal(any()) }
    }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val GRN = "grn:$ME:$DB_ID"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
    }
}
