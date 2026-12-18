package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.FakeDatabaseProvisioner
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.UserActor
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals

class LinkedDatabaseExtenderTest {
    private val repository = mockk<DatabaseRepository> { every { saveAndFlush(any()) } answers { firstArg() } }
    private val provisioner = FakeDatabaseProvisioner()
    private val loader =
        ServiceResourceLoader(AuthorizationPolicy(mockk<TeamMembershipReader>()), mockk<AuthorizationAuditLogger>(relaxed = true))
    private val extender =
        LinkedDatabaseExtender(
            repository,
            loader,
            DatabaseResourceReader(repository),
            mockk<ObjectProvider<SharedDatabaseProvisioner>> { every { ifAvailable } returns provisioner },
        )

    @Test
    fun `앱보다 먼저 만료되는 DB만 앱 만료 시각까지 늘리고 정지를 푼다`() {
        val earlier = database(DB_ID, NOW.minus(Duration.ofDays(1))).apply { suspend() }
        val later = database(OTHER_DB_ID, UNTIL.plus(Duration.ofDays(1)))
        provisioner.create(DB_ID, "Abcdefghijklmnopqrstuvwx1234", 10)
        provisioner.lock(DB_ID)

        extender.extendUntil(UserActor(ME), listOf(grn(DB_ID), grn(OTHER_DB_ID)), UNTIL)

        assertEquals(UNTIL, earlier.expiresAt)
        assertEquals(DatabaseStatus.ACTIVE, earlier.status)
        assertEquals(false, provisioner.account(DB_ID)?.locked)
        assertEquals(UNTIL.plus(Duration.ofDays(1)), later.expiresAt)
        verify(exactly = 0) { repository.saveAndFlush(later) }
    }

    @Test
    fun `볼 수 없거나 지워진 DB는 건너뛴다`() {
        every { repository.findByIdAndDeletedAtIsNull(DB_ID) } returns null

        extender.extendUntil(UserActor(ME), listOf(grn(DB_ID)), UNTIL)

        verify(exactly = 0) { repository.saveAndFlush(any()) }
    }

    private fun database(
        id: String,
        expiresAt: Instant,
    ) = Database.create(id, "주문 DB", Owner.User(ME), DatabaseEngine.MYSQL, ME, expiresAt).apply {
        markActive()
        every { repository.findByIdAndDeletedAtIsNull(id) } returns this
    }

    private fun grn(id: String) = "grn:$ME:$id"

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val DB_ID = "db-k3m9x2p7q4ta"
        const val OTHER_DB_ID = "db-m4n8x2p7q4tb"
        val NOW: Instant = Instant.parse("2026-12-07T00:00:00Z")
        val UNTIL: Instant = NOW.plus(Duration.ofDays(13))
    }
}
