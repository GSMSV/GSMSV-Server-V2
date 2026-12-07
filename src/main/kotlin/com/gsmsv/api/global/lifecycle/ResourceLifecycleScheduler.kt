package com.gsmsv.api.global.lifecycle

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 만료 스케줄러. 분 단위로 돌고, 서버가 여러 대여도 한 대만 돌도록 PostgreSQL advisory lock을 잡는다
 * (Contracts-V2 기능별 정책 8번 "실행 주체").
 */
@Component
@ConditionalOnProperty("gsmsv.lifecycle.scheduler-enabled", havingValue = "true", matchIfMissing = true)
class ResourceLifecycleScheduler(
    private val lifecycleService: ResourceLifecycleService,
    private val jdbcTemplate: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) {
    private val lockTransaction = TransactionTemplate(transactionManager)

    @Scheduled(fixedDelayString = "\${gsmsv.lifecycle.poll-interval:PT1M}")
    fun run() {
        lockTransaction.executeWithoutResult {
            val locked = jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, LOCK_KEY)
            if (locked == true) lifecycleService.runOnce()
        }
    }

    companion object {
        const val LOCK_KEY = 7_770_090L
    }
}
