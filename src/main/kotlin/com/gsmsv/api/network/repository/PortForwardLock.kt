package com.gsmsv.api.network.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementCallback
import org.springframework.stereotype.Repository

@Repository
class PortForwardLock(
    private val jdbcTemplate: JdbcTemplate,
) {
    /**
     * 한 VM의 포트포워딩을 바꾸는 트랜잭션을 하나씩 차례로 돌린다. 트랜잭션이 끝나면 풀린다.
     *
     * 포트 집합은 VM 단위로 통째로 교체하므로, 두 요청이 서로의 새 행을 못 본 채 집합을 보내면 나중 요청이 앞 요청의 룰을 지운다.
     * 커스텀 개수 검사와 삽입도 이 잠금 안에서 함께 직렬화된다. 다른 VM과의 외부 포트 충돌은 유니크 제약이 막는다.
     */
    fun lock(vmId: String) {
        jdbcTemplate.execute(
            "select pg_advisory_xact_lock(hashtext(?))",
            PreparedStatementCallback { statement ->
                statement.setString(1, LOCK_KEY_PREFIX + vmId)
                statement.execute()
            },
        )
    }

    private companion object {
        const val LOCK_KEY_PREFIX = "network:port-forwards:"
    }
}
