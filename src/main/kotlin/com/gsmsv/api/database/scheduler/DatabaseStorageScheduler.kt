package com.gsmsv.api.database.scheduler

import com.gsmsv.api.database.service.DatabaseStorageMonitor
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** DB 용량을 주기적으로 잰다. 서버가 여러 대여도 한 대만 돌도록 PostgreSQL advisory lock을 잡는다 */
@Component
@ConditionalOnProperty("gsmsv.database.usage.enabled", havingValue = "true", matchIfMissing = true)
class DatabaseStorageScheduler(
    private val monitor: DatabaseStorageMonitor,
    private val jdbcTemplate: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) {
    private val lockTransaction = TransactionTemplate(transactionManager)

    @Scheduled(fixedDelayString = "\${gsmsv.database.usage.interval:PT10M}")
    fun run() {
        lockTransaction.executeWithoutResult {
            val locked = jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, LOCK_KEY)
            if (locked == true) monitor.runOnce()
        }
    }

    private companion object {
        // 만료 스케줄러(7_770_090)와 다른 키를 쓴다
        const val LOCK_KEY = 7_770_095L
    }
}
