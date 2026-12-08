package com.gsmsv.api.global.lock

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementCallback
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * PostgreSQL advisory lock을 잡는 한 곳 (#242). 서버가 여러 대여도 같은 키는 한 번에 하나만 잡는다.
 *
 * 모든 잠금은 트랜잭션 단위(`_xact_`)라 트랜잭션이 끝나면 저절로 풀린다. 트랜잭션 밖에서 부르면 잡자마자 풀려
 * 아무것도 막지 못하므로 바로 실패시킨다.
 *
 * 문자열 키([lock])와 숫자 키([tryLock])는 PostgreSQL에서 키 공간이 다른 두 형식(정수 2개 / bigint 1개)을 쓴다.
 * 그래서 문자열의 해시가 우연히 [PollLockKey]의 숫자와 같아도 서로 막지 않는다.
 */
@Component
class AdvisoryLock(
    private val jdbcTemplate: JdbcTemplate,
) {
    /**
     * [key]를 지금 트랜잭션이 끝날 때까지 기다려서 잡는다. 요청 안에서 "검사한 뒤 저장"을 한 줄로 세울 때 쓴다.
     *
     * 키는 `{도메인}:{용도}` 또는 `{도메인}:{용도}:{대상}`이다 (예: `vm:create`, `database:quota:TEAM:team-…`).
     * 도메인마다 모양이 달라 겹침을 눈으로 확인하기 어려웠던 것을 막으려고 형식을 검사한다.
     */
    fun lock(key: String) {
        require(KEY_FORMAT.matches(key)) { "잠금 키 형식이 아닙니다: $key" }
        requireTransaction()
        jdbcTemplate.execute(
            "SELECT pg_advisory_xact_lock(?, hashtext(?))",
            PreparedStatementCallback { statement ->
                statement.setInt(1, STRING_KEY_SPACE)
                statement.setString(2, key)
                statement.execute()
            },
        )
    }

    /** 폴러·스케줄러용. 기다리지 않고 잡았는지만 돌려준다. 다른 서버가 잡고 있으면 이번 차례는 건너뛴다 */
    fun tryLock(key: PollLockKey): Boolean {
        requireTransaction()
        return jdbcTemplate.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, key.id) == true
    }

    private fun requireTransaction() {
        check(TransactionSynchronizationManager.isActualTransactionActive()) { "advisory lock은 트랜잭션 안에서만 잡는다." }
    }

    private companion object {
        val KEY_FORMAT = Regex("^[a-z]+:[a-z-]+(:.+)?$")

        /** 문자열 키의 첫 번째 정수. 다른 용도의 정수 2개 키가 생기면 다른 값을 쓴다 */
        const val STRING_KEY_SPACE = 1
    }
}
