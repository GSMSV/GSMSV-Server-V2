package com.gsmsv.api.network.repository

import com.zaxxer.hikari.HikariDataSource
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Repository
import java.sql.Connection
import java.util.concurrent.Semaphore
import javax.sql.DataSource

private val log = KotlinLogging.logger {}

/**
 * VM 하나의 방화벽 맞추기 요청을 한 번에 하나씩 보내게 하는 차례 잠금 (내부 API 공통 규약 4.1).
 *
 * 두 요청이 거꾸로 도착하면 옛 상태가 마지막이 되므로, 서버가 여러 대여도 지켜지게 DB 세션 잠금으로 차례를 잡는다.
 * Go 응답을 기다리는 동안 트랜잭션을 열어 두지 않도록(7장) 트랜잭션과 따로 연결 하나를 잡아 잠금만 건다.
 * 개수 검사와 추가도 이 차례 안에서 하므로 한도를 넘겨 저장되지 않는다.
 *
 * 잠금을 쥔 요청은 트랜잭션용 연결이 하나 더 필요하다. 잠금용 연결 수를 묶지 않으면 동시 요청이 풀을 모두 잠금용으로 잡고
 * 서로 트랜잭션 연결을 기다리며 멈춘다. 그래서 잠금용 연결은 풀의 절반까지만 잡는다 (서버 한 대 안의 제한이고, 풀도 서버마다 따로다).
 */
@Repository
class FirewallSyncLock(
    private val dataSource: DataSource,
) {
    private val lockConnections = Semaphore(lockConnectionLimit(dataSource), true)

    fun <T> withLock(
        vmId: String,
        block: () -> T,
    ): T {
        lockConnections.acquire()
        try {
            return dataSource.connection.use { connection -> runLocked(connection, vmId, block) }
        } finally {
            lockConnections.release()
        }
    }

    private fun <T> runLocked(
        connection: Connection,
        vmId: String,
        block: () -> T,
    ): T {
        execute(connection, "select pg_advisory_lock(hashtext(?))", vmId)
        var failure: Throwable? = null
        try {
            return block()
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            unlockOrDiscard(connection, vmId, failure)
        }
    }

    /**
     * 잠금을 푼다. 풀지 못하면 세션 잠금이 남은 연결이 풀로 돌아가 같은 VM의 다음 요청이 계속 기다리므로, 연결을 버려 DB가 잠금을 풀게 한다.
     * 풀기 실패로 [block]의 원래 예외를 가리지 않는다. [block]이 성공했으면 요청은 성공으로 끝낸다 (DB와 Go 반영은 이미 끝났다)
     */
    private fun unlockOrDiscard(
        connection: Connection,
        vmId: String,
        failure: Throwable?,
    ) {
        try {
            execute(connection, "select pg_advisory_unlock(hashtext(?))", vmId)
        } catch (e: Exception) {
            log.warn { "방화벽 차례 잠금을 풀지 못해 연결을 버린다: vmId=$vmId" }
            failure?.addSuppressed(e)
            discard(connection)
        }
    }

    private fun discard(connection: Connection) {
        try {
            if (dataSource.isWrapperFor(HikariDataSource::class.java)) {
                dataSource.unwrap(HikariDataSource::class.java).evictConnection(connection)
            } else {
                connection.abort(Runnable::run)
            }
        } catch (e: Exception) {
            log.warn(e) { "방화벽 차례 잠금 연결을 버리지 못했다" }
        }
    }

    private fun execute(
        connection: Connection,
        sql: String,
        vmId: String,
    ) {
        connection.prepareStatement(sql).use { statement ->
            statement.setString(1, "$KEY_PREFIX$vmId")
            statement.execute()
        }
    }

    private companion object {
        const val KEY_PREFIX = "network:firewall:"
        const val FALLBACK_POOL_SIZE = 10

        /** 풀 크기를 모르면 Hikari 기본값(10)으로 본다 */
        fun lockConnectionLimit(dataSource: DataSource): Int {
            val poolSize =
                if (dataSource.isWrapperFor(HikariDataSource::class.java)) {
                    dataSource.unwrap(HikariDataSource::class.java).maximumPoolSize
                } else {
                    FALLBACK_POOL_SIZE
                }
            return maxOf(1, poolSize / 2)
        }
    }
}
