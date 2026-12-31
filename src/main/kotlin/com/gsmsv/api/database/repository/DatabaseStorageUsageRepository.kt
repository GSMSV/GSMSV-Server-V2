package com.gsmsv.api.database.repository

import com.gsmsv.api.database.domain.DatabaseStorageLevel
import com.gsmsv.api.global.authorization.Owner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** [measuredAt]은 합친 DB 가운데 가장 오래된 측정 시각이고, 측정한 DB가 없으면 `null`이다 */
data class OwnerStorageUsage(
    val usedBytes: Long,
    val measuredAt: Instant?,
)

/** 공유 DB 서버에서 잰 용량과 소유자별 용량 단계 */
@Repository
class DatabaseStorageUsageRepository(
    private val jdbcTemplate: JdbcTemplate,
) {
    fun saveAll(
        usedBytesById: Map<String, Long>,
        measuredAt: Instant,
    ) {
        val at = OffsetDateTime.ofInstant(measuredAt, ZoneOffset.UTC)
        jdbcTemplate.batchUpdate(
            """
            INSERT INTO database_storage_usages (database_id, used_bytes, measured_at) VALUES (?, ?, ?)
            ON CONFLICT (database_id) DO UPDATE SET used_bytes = EXCLUDED.used_bytes, measured_at = EXCLUDED.measured_at
            """.trimIndent(),
            usedBytesById.map { (id, bytes) -> arrayOf<Any>(id, bytes, at) },
        )
    }

    fun findUsedBytes(databaseId: String): Long? =
        jdbcTemplate
            .queryForList("SELECT used_bytes FROM database_storage_usages WHERE database_id = ?", Long::class.java, databaseId)
            .firstOrNull()

    /** 삭제가 끝난 DB는 빼고 더한다 */
    fun sumByOwner(owner: Owner): OwnerStorageUsage =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(u.used_bytes), 0) AS used_bytes, MIN(u.measured_at) AS measured_at
                FROM databases d
                JOIN database_storage_usages u ON u.database_id = d.id
                WHERE d.owner_type = ? AND d.owner_id = ? AND d.isolation = 'SHARED' AND d.deleted_at IS NULL
                """.trimIndent(),
                { rows, _ ->
                    OwnerStorageUsage(
                        rows.getLong("used_bytes"),
                        rows.getObject("measured_at", OffsetDateTime::class.java)?.toInstant(),
                    )
                },
                typeOf(owner),
                owner.id,
            ),
        )

    fun findLevel(owner: Owner): DatabaseStorageLevel =
        jdbcTemplate
            .queryForList(
                "SELECT level FROM database_storage_levels WHERE owner_type = ? AND owner_id = ?",
                String::class.java,
                typeOf(owner),
                owner.id,
            ).firstOrNull()
            ?.let(DatabaseStorageLevel::valueOf) ?: DatabaseStorageLevel.NORMAL

    fun saveLevel(
        owner: Owner,
        level: DatabaseStorageLevel,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO database_storage_levels (owner_type, owner_id, level) VALUES (?, ?, ?)
            ON CONFLICT (owner_type, owner_id) DO UPDATE SET level = EXCLUDED.level
            """.trimIndent(),
            typeOf(owner),
            owner.id,
            level.name,
        )
    }

    private fun typeOf(owner: Owner): String =
        when (owner) {
            is Owner.User -> "USER"
            is Owner.Team -> "TEAM"
        }
}
