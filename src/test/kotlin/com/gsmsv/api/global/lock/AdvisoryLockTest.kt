package com.gsmsv.api.global.lock

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementCallback
import org.springframework.transaction.support.TransactionSynchronizationManager
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdvisoryLockTest {
    private val jdbcTemplate = mockk<JdbcTemplate>(relaxed = true)
    private val lock = AdvisoryLock(jdbcTemplate)

    @AfterEach
    fun clear() {
        TransactionSynchronizationManager.setActualTransactionActive(false)
    }

    @Test
    fun `문자열 키는 정수 2개 형식으로 기다려서 잡는다`() {
        TransactionSynchronizationManager.setActualTransactionActive(true)

        lock.lock("vm:operation:vm-k3m9x2p7q4ta")

        verify { jdbcTemplate.execute("SELECT pg_advisory_xact_lock(?, hashtext(?))", any<PreparedStatementCallback<Any>>()) }
    }

    @Test
    fun `키가 도메인 용도 대상 형식이 아니면 잡지 않는다`() {
        TransactionSynchronizationManager.setActualTransactionActive(true)

        listOf("vm-create", "USER:user-a1b2c3d4e5f6", "DATABASE:USER:user-a1b2c3d4e5f6", "vm:", "").forEach { key ->
            assertFailsWith<IllegalArgumentException>(key) { lock.lock(key) }
        }
        verify(exactly = 0) { jdbcTemplate.execute(any<String>(), any<PreparedStatementCallback<Any>>()) }
    }

    @Test
    fun `트랜잭션 밖에서는 잡자마자 풀리므로 실패한다`() {
        assertFailsWith<IllegalStateException> { lock.lock("vm:create") }
        assertFailsWith<IllegalStateException> { lock.tryLock(PollLockKey.DATABASE_BACKUP) }
    }

    @Test
    fun `폴러 키는 기다리지 않고 잡았는지만 돌려준다`() {
        TransactionSynchronizationManager.setActualTransactionActive(true)
        every { jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, 7_770_081L) } returns true
        every { jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, 7_770_084L) } returns null

        assertTrue(lock.tryLock(PollLockKey.DATABASE_DELETION))
        assertFalse(lock.tryLock(PollLockKey.APP_SERVICE_DELETION))
    }

    @Test
    fun `폴러 키의 숫자는 서로 겹치지 않는다`() {
        val duplicated = PollLockKey.entries.groupBy { it.id }.filterValues { it.size > 1 }

        assertEquals(emptyMap(), duplicated)
    }
}
