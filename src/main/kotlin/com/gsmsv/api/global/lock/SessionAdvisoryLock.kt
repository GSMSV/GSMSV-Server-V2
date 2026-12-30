package com.gsmsv.api.global.lock

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.zaxxer.hikari.HikariDataSource
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

private val log = KotlinLogging.logger {}

/**
 * 트랜잭션과 따로 잡는 PostgreSQL 세션 잠금. Infra 응답을 기다리는 동안 DB 트랜잭션을 열어 두지 않으면서 차례를 지킬 때 쓴다
 * (내부 API 공통 규약 4.1·7장). 연결 하나를 따로 잡아 잠금만 걸고, 작업이 끝나거나 예외가 나면 푼다. 서버가 죽으면 DB가 푼다.
 *
 * 잠금을 쥔 작업은 트랜잭션용 연결이 하나 더 필요하다. 잠금용 연결 수를 묶지 않으면 동시 요청이 풀을 모두 잠금용으로 잡고
 * 서로 트랜잭션 연결을 기다리며 멈춘다. 그래서 [withLock]의 연결은 모든 키를 합쳐 풀의 절반까지만 잡는다
 * (서버 한 대 안의 제한이고, 풀도 서버마다 따로다). [withLock] 안에서 [withLock]을 다시 부르면 이 제한에 스스로 막힐 수 있어 겹쳐 쓰지 않는다.
 *
 * 같은 키를 기다리는 요청은 이 서버 안에서 먼저 줄을 세우고, 맨 앞 하나만 연결을 잡는다. 그래서 한 키에 요청이 몰려도
 * (모든 VM이 함께 쓰는 HTTPS 라우트 등) 잠금용 연결을 서버마다 하나만 쓰고, 다른 키의 요청을 막지 않는다.
 */
@Component
class SessionAdvisoryLock(
    private val dataSource: DataSource,
    private val waitLimit: Duration = WAIT_LIMIT,
) {
    /** 이 서버 안에서 키 하나의 차례. [users]는 차례를 쥐었거나 기다리는 요청 수이고, 0이 되면 [turns]에서 뺀다 */
    private class Turn {
        val semaphore = Semaphore(1, true)
        var users = 0
    }

    private val turns = HashMap<String, Turn>()
    private val lockConnections = Semaphore(lockConnectionLimit(dataSource), true)

    /**
     * [key]의 차례가 올 때까지 기다렸다가 [block]을 돌린다. 기다리는 시간은 모두 합쳐 [WAIT_LIMIT]까지다
     * (풀에서 연결을 받는 시간은 풀의 제한을 따른다).
     *
     * @throws BusinessException 그 안에 차례가 오지 않으면 503 `UPSTREAM_UNAVAILABLE`. [block]은 돌지 않았다
     * @throws IllegalStateException 트랜잭션 안에서 불렀을 때. 바깥 트랜잭션이 커밋하기 전에 잠금이 풀려 차례가 지켜지지 않고,
     *   Infra를 기다리는 동안 바깥 트랜잭션이 열려 있게 된다
     */
    fun <T> withLock(
        key: String,
        block: () -> T,
    ): T {
        requireNoTransaction()
        val deadline = System.nanoTime() + waitLimit.toNanos()
        return withTurn(key) { turn ->
            withPermit(turn, key, deadline) {
                withPermit(lockConnections, key, deadline) {
                    dataSource.connection.use { connection ->
                        acquire(connection, key, deadline)
                        runLocked(connection, key, block) { execute(connection, "select pg_advisory_unlock(hashtext(?))", key) }
                    }
                }
            }
        }
    }

    /**
     * 다른 서버나 스레드가 [key]를 쥐고 있으면 기다리지 않고 false를 돌려준다. 여러 서버 중 한 대만 도는 배경 작업에 쓴다.
     *
     * [block] 안에서 [withLock]을 부를 수 있게 잠금용 연결 수 제한에 넣지 않는다. 그래서 요청마다 부르지 않고, 키마다 한 스레드만 부른다.
     *
     * @throws IllegalStateException 트랜잭션 안에서 불렀을 때
     */
    fun tryWithLock(
        key: Long,
        block: () -> Unit,
    ): Boolean {
        requireNoTransaction()
        return dataSource.connection.use { connection ->
            val locked =
                connection.prepareStatement("select pg_try_advisory_lock(?)").use { statement ->
                    statement.setLong(1, key)
                    statement.executeQuery().use { it.next() && it.getBoolean(1) }
                }
            if (locked) {
                runLocked(connection, key, block) {
                    connection.prepareStatement("select pg_advisory_unlock(?)").use { statement ->
                        statement.setLong(1, key)
                        statement.execute()
                    }
                }
            }
            locked
        }
    }

    private fun requireNoTransaction() {
        check(!TransactionSynchronizationManager.isActualTransactionActive()) { "세션 잠금은 트랜잭션 밖에서만 잡습니다." }
    }

    private fun <T> withTurn(
        key: String,
        block: (Semaphore) -> T,
    ): T {
        val turn = synchronized(turns) { turns.getOrPut(key) { Turn() }.also { it.users++ } }
        try {
            return block(turn.semaphore)
        } finally {
            synchronized(turns) { if (--turn.users == 0) turns.remove(key) }
        }
    }

    private fun <T> withPermit(
        semaphore: Semaphore,
        key: String,
        deadline: Long,
        block: () -> T,
    ): T {
        if (!semaphore.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw waitedTooLong(key)
        try {
            return block()
        } finally {
            semaphore.release()
        }
    }

    /** 다른 서버가 쥔 잠금을 [deadline]까지 기다린다. 세션 설정(`lock_timeout`)은 풀로 돌아간 연결에 남으므로 문장 단위 제한을 쓴다 */
    private fun acquire(
        connection: Connection,
        key: String,
        deadline: Long,
    ) {
        // 0은 제한 없음이라 남은 시간이 없어도 1초는 준다
        val seconds =
            TimeUnit.NANOSECONDS
                .toSeconds(deadline - System.nanoTime())
                .coerceAtLeast(1)
                .toInt()
        try {
            execute(connection, "select pg_advisory_lock(hashtext(?))", key, seconds)
        } catch (e: Exception) {
            // 응답만 받지 못했고 잠금은 잡혔을 수 있다. 그 연결을 풀에 돌려주지 않는다
            discard(connection)
            if (e is SQLException && e.sqlState == QUERY_CANCELED) throw waitedTooLong(key)
            throw e
        }
    }

    private fun waitedTooLong(key: String): BusinessException {
        log.warn { "세션 잠금 차례가 제한 시간 안에 오지 않았다: key=$key" }
        return BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE, message = WAITED_TOO_LONG_MESSAGE)
    }

    /**
     * 끝나면 [unlock]한다. 풀지 못하면 세션 잠금이 남은 연결이 풀로 돌아가 같은 키의 다음 요청이 계속 기다리므로, 연결을 버려 DB가 잠금을 풀게 한다.
     * 풀기 실패로 [block]의 원래 예외를 가리지 않는다. [block]이 성공했으면 성공으로 끝낸다 (DB와 Infra 반영은 이미 끝났다)
     */
    private fun <T> runLocked(
        connection: Connection,
        key: Any,
        block: () -> T,
        unlock: () -> Unit,
    ): T {
        var failure: Throwable? = null
        try {
            return block()
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            try {
                unlock()
            } catch (e: Exception) {
                log.warn { "세션 잠금을 풀지 못해 연결을 버린다: key=$key" }
                failure?.addSuppressed(e)
                discard(connection)
            }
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
            log.warn(e) { "세션 잠금 연결을 버리지 못했다" }
        }
    }

    private fun execute(
        connection: Connection,
        sql: String,
        key: String,
        timeoutSeconds: Int? = null,
    ) {
        connection.prepareStatement(sql).use { statement ->
            timeoutSeconds?.let { statement.queryTimeout = it }
            statement.setString(1, key)
            statement.execute()
        }
    }

    companion object {
        /**
         * [withLock]이 차례를 기다리는 최대 시간. 앞 요청이 Infra 호출 하나를 제한 시간(12초)까지 써도 다음 요청은 이어서 돌 수 있는 값이다.
         * VM 삭제 폴러의 유예 시간이 이 값으로 계산된다
         */
        val WAIT_LIMIT: Duration = Duration.ofSeconds(20)

        private const val FALLBACK_POOL_SIZE = 10

        /** PostgreSQL `query_canceled`. 문장 제한 시간을 넘으면 드라이버가 취소하고 이 상태로 알린다 */
        private const val QUERY_CANCELED = "57014"

        private const val WAITED_TOO_LONG_MESSAGE = "앞선 요청을 처리하고 있습니다. 잠시 뒤 다시 시도해 주세요."

        /** 풀 크기를 모르면 Hikari 기본값(10)으로 본다 */
        private fun lockConnectionLimit(dataSource: DataSource): Int {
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
