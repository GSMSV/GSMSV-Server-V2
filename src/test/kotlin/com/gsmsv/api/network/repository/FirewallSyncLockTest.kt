package com.gsmsv.api.network.repository

import com.zaxxer.hikari.HikariDataSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FirewallSyncLockTest {
    @Test
    fun `잠그고 작업한 뒤 같은 키로 푼다`() {
        val statement = statement()
        val connection = connection(statement)
        val lock = FirewallSyncLock(plainDataSource(connection))

        val result = lock.withLock(VM_ID) { "끝" }

        assertEquals("끝", result)
        verify { connection.prepareStatement("select pg_advisory_lock(hashtext(?))") }
        verify { connection.prepareStatement("select pg_advisory_unlock(hashtext(?))") }
        verify(exactly = 2) { statement.setString(1, "network:firewall:$VM_ID") }
        verify { connection.close() }
    }

    @Test
    fun `풀기에 실패해도 작업의 원래 예외를 가리지 않고 연결을 버려 잠금이 풀리게 한다`() {
        val connection = connection(statement(), unlockFails = true)
        val lock = FirewallSyncLock(plainDataSource(connection))
        val original = IllegalStateException("Go 반영 실패")

        val thrown = assertFailsWith<IllegalStateException> { lock.withLock(VM_ID) { throw original } }

        assertSame(original, thrown)
        assertTrue(thrown.suppressed.single() is SQLException)
        verify { connection.abort(any()) }
    }

    @Test
    fun `작업이 성공했으면 풀기에 실패해도 결과를 돌려주고 Hikari 풀에서 연결을 뺀다`() {
        val connection = connection(statement(), unlockFails = true)
        val hikari = mockk<HikariDataSource>(relaxed = true) { every { maximumPoolSize } returns 10 }
        val lock = FirewallSyncLock(hikariDataSource(connection, hikari))

        assertEquals(1, lock.withLock(VM_ID) { 1 })

        verify { hikari.evictConnection(connection) }
    }

    @Test
    fun `잠금용 연결은 풀의 절반까지만 잡아 트랜잭션 연결이 남게 한다`() {
        // 풀 2개면 잠금용 연결은 1개다. 두 번째 요청은 첫 요청이 끝날 때까지 연결을 잡지 않는다
        val hikari = mockk<HikariDataSource> { every { maximumPoolSize } returns 2 }
        val lock = FirewallSyncLock(hikariDataSource(connection(statement()), hikari))
        val inside = AtomicInteger()
        val maxInside = AtomicInteger()
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)

        val first =
            thread {
                lock.withLock("vm-a2b3c4d5e6f7") {
                    maxInside.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                    firstEntered.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                    inside.decrementAndGet()
                }
            }
        firstEntered.await(5, TimeUnit.SECONDS)
        val second =
            thread {
                lock.withLock(VM_ID) {
                    maxInside.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                    inside.decrementAndGet()
                }
            }
        Thread.sleep(200)
        releaseFirst.countDown()
        first.join(5_000)
        second.join(5_000)

        assertEquals(1, maxInside.get())
    }

    private fun statement(): PreparedStatement = mockk(relaxed = true)

    private fun connection(
        statement: PreparedStatement,
        unlockFails: Boolean = false,
    ): Connection =
        mockk(relaxed = true) {
            every { prepareStatement("select pg_advisory_lock(hashtext(?))") } returns statement
            if (unlockFails) {
                every { prepareStatement("select pg_advisory_unlock(hashtext(?))") } throws SQLException("연결 끊김")
            } else {
                every { prepareStatement("select pg_advisory_unlock(hashtext(?))") } returns statement
            }
        }

    private fun plainDataSource(connection: Connection): DataSource =
        mockk {
            every { isWrapperFor(HikariDataSource::class.java) } returns false
            every { getConnection() } returns connection
        }

    private fun hikariDataSource(
        connection: Connection,
        hikari: HikariDataSource,
    ): DataSource =
        mockk {
            every { isWrapperFor(HikariDataSource::class.java) } returns true
            every { unwrap(HikariDataSource::class.java) } returns hikari
            every { getConnection() } returns connection
        }

    private companion object {
        const val VM_ID = "vm-k3m9x2p7q4ta"
    }
}
