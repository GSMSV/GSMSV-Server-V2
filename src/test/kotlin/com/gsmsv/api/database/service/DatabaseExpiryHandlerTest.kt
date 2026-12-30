package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.FakeDatabaseProvisioner
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.lifecycle.StopResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import java.time.Instant
import kotlin.test.assertEquals

class DatabaseExpiryHandlerTest {
    private val repository = mockk<DatabaseRepository> { every { saveAndFlush(any()) } answers { firstArg() } }
    private val provisioner = FakeDatabaseProvisioner()
    private val available = mockk<ObjectProvider<SharedDatabaseProvisioner>> { every { ifAvailable } returns provisioner }
    private val deletionService = mockk<DatabaseDeletionService>(relaxed = true)

    private fun handler(provider: ObjectProvider<SharedDatabaseProvisioner> = available) =
        DatabaseExpiryHandler(repository, mockk<ServiceResourceLoader>(), DatabaseResourceReader(repository), deletionService, provider)

    @Test
    fun `정지하면 상태를 바꾸고 계정을 잠근다`() {
        val database = activeDatabase()
        provisioner.create(DB_ID, "Abcdefghijklmnopqrstuvwx1234", 10)

        handler().suspend(database)
        val result = handler().stop(database, attempt = 0)

        assertEquals(DatabaseStatus.SUSPENDED, database.status)
        assertEquals(StopResult.STOPPED, result)
        assertEquals(true, provisioner.account(DB_ID)?.locked)
        verify { repository.saveAndFlush(database) }
    }

    @Test
    fun `공유 DB 서버에 닿지 못하면 다음 회차에 다시 잠근다`() {
        val database = activeDatabase().apply { suspend() }
        val unavailable = mockk<ObjectProvider<SharedDatabaseProvisioner>> { every { ifAvailable } returns null }

        assertEquals(StopResult.RETRY, handler(unavailable).stop(database, attempt = 0))
    }

    @Test
    fun `삭제는 확인 헤더 없는 만료 삭제로 맡긴다`() {
        val database = activeDatabase().apply { suspend() }

        handler().delete(database)

        verify { deletionService.beginExpiryDeletion(database) }
    }

    private fun activeDatabase() = Database.create(DB_ID, "주문 DB", Owner.User(ME), DatabaseEngine.MYSQL, ME, NOW).apply { markActive() }

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val DB_ID = "db-k3m9x2p7q4ta"
        val NOW: Instant = Instant.parse("2026-12-07T00:00:00Z")
    }
}
