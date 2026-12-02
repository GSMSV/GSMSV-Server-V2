package com.gsmsv.api.database.service

import com.gsmsv.api.database.crypto.DatabasePasswordCipher
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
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
    private val notifications = mockk<NotificationSender>(relaxed = true)
    private val jdbc = mockk<JdbcTemplate>()
    private val poller =
        DatabaseProvisionPoller(
            operations,
            loader,
            reader,
            repository,
            cipherProvider,
            provisionerProvider,
            notifications,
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
    fun `공유 DB 서버에 만들고 비밀번호를 암호화해 저장한 뒤 성공으로 마무리한다`() {
        poller.poll()

        verifyOrder {
            provisioner.drop(DB_ID)
            provisioner.create(DB_ID, any(), database.maxConnections)
            operations.finishWithoutJob(OPERATION_ID, null)
        }
        assertEquals(DatabaseStatus.ACTIVE, database.status)
        assertEquals("encrypted", database.passwordEncrypted)
        verify { notifications.send(Owner.User(ME), match { it.category == NotificationCategory.RESOURCE_CREATED }) }
    }

    @Test
    fun `공유 DB 서버에서 실패하면 DB와 작업을 실패로 남기고 알린다`() {
        every { provisioner.create(any(), any(), any()) } throws IllegalStateException("mysql 실패")

        poller.poll()

        assertEquals(DatabaseStatus.FAILED, database.status)
        verify { operations.finishWithoutJob(OPERATION_ID, match { it.code == "UPSTREAM_UNAVAILABLE" }) }
        verify { notifications.send(Owner.User(ME), match { it.category == NotificationCategory.RESOURCE_FAILED }) }
    }

    @Test
    fun `성공을 기록하지 못하면 만든 database를 지운다`() {
        every { operations.finishWithoutJob(OPERATION_ID, null) } throws IllegalStateException("기록 실패")

        poller.poll()

        verifyOrder {
            provisioner.create(DB_ID, any(), any())
            provisioner.drop(DB_ID)
        }
        verify { notifications.send(any(), match { it.category == NotificationCategory.RESOURCE_FAILED }) }
    }

    @Test
    fun `이미 결과를 남긴 DB면 다시 만들지 않고 작업만 마무리한다`() {
        database.markActive()

        poller.poll()

        verify(exactly = 0) { provisioner.create(any(), any(), any()) }
        verify { operations.finishWithoutJob(OPERATION_ID, null) }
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
