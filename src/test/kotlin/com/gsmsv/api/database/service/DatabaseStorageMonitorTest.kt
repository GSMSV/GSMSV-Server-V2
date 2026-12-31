package com.gsmsv.api.database.service

import com.gsmsv.api.database.config.DatabaseProperties
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStorageLevel
import com.gsmsv.api.database.provisioner.DatabaseProvisioningException
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.database.repository.DatabaseStorageUsageRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationSender
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DatabaseStorageMonitorTest {
    private val now = Instant.parse("2026-12-31T00:00:00Z")
    private val owner = Owner.User("user-7k9m2x4p8qwz")
    private val first = activeDatabase("db-k3m9x2p7q4ta")
    private val second = activeDatabase("db-m4n8y3q6r5vb")

    private val databaseRepository = mockk<DatabaseRepository>()
    private val usageRepository = mockk<DatabaseStorageUsageRepository>(relaxed = true)
    private val usageReader = mockk<DatabaseUsageReader>()
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<DatabaseResourceReader>()
    private val provisioner = mockk<SharedDatabaseProvisioner>(relaxed = true)
    private val provider = mockk<ObjectProvider<SharedDatabaseProvisioner>>()
    private val notificationSender = mockk<NotificationSender>(relaxed = true)
    private val monitor =
        DatabaseStorageMonitor(
            databaseRepository,
            usageRepository,
            usageReader,
            loader,
            reader,
            provider,
            notificationSender,
            DatabaseProperties(DatabaseProperties.Connection("db.example.com"), DatabaseProperties.StorageLimit(1.0, 2.0)),
            mockk<PlatformTransactionManager>(relaxed = true),
            Clock.fixed(now, ZoneOffset.UTC),
        )

    @BeforeEach
    fun setUp() {
        every { provider.ifAvailable } returns provisioner
        every { databaseRepository.findAllByIsolationAndStatusInAndDeletedAtIsNull(any(), any()) } returns listOf(first, second)
        every { databaseRepository.saveAndFlush(any<Database>()) } answers { firstArg() }
        every { provisioner.measureUsedBytes() } returns mapOf(first.id to 100L)
        listOf(first, second).forEach {
            every { loader.load(SystemActor, "grn:${owner.id}:${it.id}", Action.VIEW, reader) } returns it
        }
    }

    @Test
    fun `측정 결과에 없는 DB는 0으로 저장한다`() {
        given(usedGib = 0.1, previous = DatabaseStorageLevel.NORMAL)

        monitor.runOnce()

        verify { usageRepository.saveAll(mapOf(first.id to 100L, second.id to 0L), now) }
        verify(exactly = 0) { notificationSender.send(any(), any()) }
        verify(exactly = 0) { provisioner.lockWrites(any()) }
    }

    @Test
    fun `80퍼센트에 닿으면 알리기만 하고 쓰기는 막지 않는다`() {
        given(usedGib = 0.8, previous = DatabaseStorageLevel.NORMAL)

        monitor.runOnce()

        verify(exactly = 1) { notificationSender.send(owner, match { it.category == NotificationCategory.DB_STORAGE_80 }) }
        verify { usageRepository.saveLevel(owner, DatabaseStorageLevel.WARNING) }
        verify(exactly = 0) { provisioner.lockWrites(any()) }
    }

    @Test
    fun `같은 단계에 머물면 다시 알리지 않는다`() {
        given(usedGib = 0.9, previous = DatabaseStorageLevel.WARNING)

        monitor.runOnce()

        verify(exactly = 0) { notificationSender.send(any(), any()) }
        verify(exactly = 0) { usageRepository.saveLevel(any(), any()) }
    }

    @Test
    fun `한도를 넘으면 소유자의 DB를 모두 쓰기 금지로 바꾸고 알린다`() {
        given(usedGib = 1.01, previous = DatabaseStorageLevel.WARNING)

        monitor.runOnce()

        verify { provisioner.lockWrites(first.id) }
        verify { provisioner.lockWrites(second.id) }
        assertEquals(listOf(true, true), listOf(first.writeLocked, second.writeLocked))
        verify(exactly = 1) { notificationSender.send(owner, match { it.category == NotificationCategory.DB_STORAGE_FULL }) }
    }

    @Test
    fun `한도 아래로 내려가면 쓰기 금지를 풀고 낮아진 단계는 알리지 않는다`() {
        first.lockWrites()
        second.lockWrites()
        given(usedGib = 0.9, previous = DatabaseStorageLevel.FULL)

        monitor.runOnce()

        verify { provisioner.unlockWrites(first.id) }
        verify { provisioner.unlockWrites(second.id) }
        assertEquals(listOf(false, false), listOf(first.writeLocked, second.writeLocked))
        verify { usageRepository.saveLevel(owner, DatabaseStorageLevel.WARNING) }
        verify(exactly = 0) { notificationSender.send(any(), any()) }
    }

    @Test
    fun `이미 막힌 소유자에게 새로 생긴 DB도 다음 회차에 막는다`() {
        first.lockWrites()
        given(usedGib = 1.5, previous = DatabaseStorageLevel.FULL)

        monitor.runOnce()

        verify(exactly = 0) { provisioner.lockWrites(first.id) }
        verify { provisioner.lockWrites(second.id) }
    }

    @Test
    fun `DB 하나의 쓰기 금지가 실패해도 나머지는 막고 실패한 DB는 풀린 상태로 남긴다`() {
        given(usedGib = 1.5, previous = DatabaseStorageLevel.NORMAL)
        every { provisioner.lockWrites(first.id) } throws DatabaseProvisioningException("실패")

        monitor.runOnce()

        assertEquals(false, first.writeLocked)
        assertEquals(true, second.writeLocked)
    }

    @Test
    fun `측정이 실패하면 앞서 잰 값과 쓰기 금지를 그대로 둔다`() {
        first.lockWrites()
        every { provisioner.measureUsedBytes() } throws DatabaseProvisioningException("실패")

        assertFailsWith<DatabaseProvisioningException> { monitor.runOnce() }

        verify(exactly = 0) { usageRepository.saveAll(any(), any()) }
        verify(exactly = 0) { provisioner.unlockWrites(any()) }
    }

    @Test
    fun `공유 DB 서버를 설정하지 않았으면 아무것도 하지 않는다`() {
        every { provider.ifAvailable } returns null

        monitor.runOnce()

        verify(exactly = 0) { usageRepository.saveAll(any(), any()) }
    }

    private fun given(
        usedGib: Double,
        previous: DatabaseStorageLevel,
    ) {
        every { usageReader.ownerUsedGib(owner) } returns usedGib
        every { usageRepository.findLevel(owner) } returns previous
    }

    private fun activeDatabase(id: String): Database =
        Database
            .create(id, "테스트", owner, DatabaseEngine.MYSQL, owner.id, now.plusSeconds(3600))
            .also { it.markActive() }
}
