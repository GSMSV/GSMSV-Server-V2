package com.gsmsv.api.vm.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.PreparedStatementCallback
import org.springframework.stereotype.Repository

/**
 * 한 VM에 작업(전원·사양 변경·삭제)을 접수하는 요청을 트랜잭션 끝까지 하나씩 처리하게 잠근다.
 *
 * "끝나지 않은 작업이 있는지" 본 뒤 operation을 등록하므로, 잠그지 않으면 두 요청이 서로의 operation을 못 보고
 * 같은 VM에 작업을 함께 맡길 수 있다. 앞 요청이 커밋해야 잠금이 풀리므로 뒤 요청은 앞 요청의 operation을 본다.
 *
 * 사양 변경은 이 잠금을 잡은 뒤 [VmCreateLock]을 잡는다. 반대 순서로 잡는 곳을 두지 않는다 (교착 방지).
 */
@Repository
class VmOperationLock(
    private val jdbcTemplate: JdbcTemplate,
) {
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
        const val LOCK_KEY_PREFIX = "vm-operation:"
    }
}
