package com.gsmsv.api.vm.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementCallback
import org.springframework.stereotype.Repository

/**
 * VM 만들기를 트랜잭션 끝까지 하나씩 처리하게 잠근다.
 *
 * 한도 합계 검사와 VM 번호·내부 IP 고르기, 노드 여유 계산은 모두 "지금 DB에 있는 VM"을 보고 정하므로
 * 두 요청이 동시에 보면 같은 번호를 고르거나 한도를 함께 넘을 수 있다. VM 만들기는 드물어서 전체를 한 줄로 세운다.
 */
@Repository
class VmCreateLock(
    private val jdbcTemplate: JdbcTemplate,
) {
    fun lock() {
        jdbcTemplate.execute(
            "select pg_advisory_xact_lock(hashtext(?))",
            PreparedStatementCallback { statement ->
                statement.setString(1, LOCK_KEY)
                statement.execute()
            },
        )
    }

    private companion object {
        const val LOCK_KEY = "vm-create"
    }
}
