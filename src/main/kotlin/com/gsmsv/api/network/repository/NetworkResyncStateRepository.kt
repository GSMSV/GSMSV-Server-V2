package com.gsmsv.api.network.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** 전체 재전송 기록. 아직 한 적이 없는 값은 null이다 */
data class NetworkResyncState(
    val handledBootId: String? = null,
    val lastFullSentAt: Instant? = null,
)

/** 전체 재전송 기록 저장소. 메서드마다 SQL 한 문장이라 트랜잭션을 걸지 않는다 */
@Repository
class NetworkResyncStateRepository(
    private val jdbcTemplate: JdbcTemplate,
) {
    fun find(): NetworkResyncState =
        jdbcTemplate
            .query("SELECT handled_boot_id, last_full_sent_at FROM network_resync_state WHERE id = 1") { rs, _ ->
                NetworkResyncState(
                    handledBootId = rs.getString("handled_boot_id"),
                    lastFullSentAt = rs.getObject("last_full_sent_at", OffsetDateTime::class.java)?.toInstant(),
                )
            }.firstOrNull() ?: NetworkResyncState()

    fun recordBootHandled(bootId: String) {
        jdbcTemplate.update(
            """
            INSERT INTO network_resync_state (id, handled_boot_id) VALUES (1, ?)
            ON CONFLICT (id) DO UPDATE SET handled_boot_id = EXCLUDED.handled_boot_id
            """.trimIndent(),
            bootId,
        )
    }

    fun recordFullSent(at: Instant) {
        jdbcTemplate.update(
            """
            INSERT INTO network_resync_state (id, last_full_sent_at) VALUES (1, ?)
            ON CONFLICT (id) DO UPDATE SET last_full_sent_at = EXCLUDED.last_full_sent_at
            """.trimIndent(),
            at.atOffset(ZoneOffset.UTC),
        )
    }
}
