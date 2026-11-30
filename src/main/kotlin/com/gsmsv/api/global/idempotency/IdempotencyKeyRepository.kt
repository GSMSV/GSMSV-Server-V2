package com.gsmsv.api.global.idempotency

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** 저장해 둔 처음 응답 */
class StoredResponse(
    val status: Int,
    val contentType: String?,
    val location: String?,
    val body: ByteArray,
)

/** 만료되지 않은 키 행. [response]가 `null`이면 처음 요청이 아직 처리 중이다 */
class IdempotencyRecord(
    val requestHash: String,
    val response: StoredResponse?,
)

/**
 * 멱등 키 저장소.
 *
 * 점유는 `INSERT ... ON CONFLICT` 한 문장이라, 같은 키로 동시에 와도 한 요청만 점유한다.
 * 만료된 행은 같은 문장에서 새 점유로 덮어써서 정리가 늦어도 키를 다시 쓸 수 있다.
 */
@Repository
class IdempotencyKeyRepository(
    private val jdbcTemplate: JdbcTemplate,
) {
    /** 키를 처리 중으로 점유한다. 만료되지 않은 행이 이미 있으면 `false` */
    fun tryClaim(
        userId: String,
        key: String,
        requestHash: String,
        claimToken: String,
        now: Instant,
        leaseExpiresAt: Instant,
    ): Boolean =
        jdbcTemplate.update(
            """
            INSERT INTO idempotency_keys (user_id, idempotency_key, request_hash, claim_token, expires_at, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (user_id, idempotency_key) DO UPDATE
            SET request_hash = EXCLUDED.request_hash,
                claim_token  = EXCLUDED.claim_token,
                status_code  = NULL,
                content_type = NULL,
                location     = NULL,
                body         = NULL,
                expires_at   = EXCLUDED.expires_at,
                created_at   = EXCLUDED.created_at
            WHERE idempotency_keys.expires_at <= EXCLUDED.created_at
            """.trimIndent(),
            userId,
            key,
            requestHash,
            claimToken,
            utc(leaseExpiresAt),
            utc(now),
        ) == 1

    fun find(
        userId: String,
        key: String,
        now: Instant,
    ): IdempotencyRecord? =
        jdbcTemplate
            .query(
                """
                SELECT request_hash, status_code, content_type, location, body
                FROM idempotency_keys
                WHERE user_id = ? AND idempotency_key = ? AND expires_at > ?
                """.trimIndent(),
                { rs, _ ->
                    val status = rs.getInt("status_code").takeUnless { rs.wasNull() }
                    IdempotencyRecord(
                        requestHash = rs.getString("request_hash"),
                        response =
                            status?.let {
                                StoredResponse(
                                    it,
                                    rs.getString("content_type"),
                                    rs.getString("location"),
                                    rs.getBytes("body") ?: ByteArray(0),
                                )
                            },
                    )
                },
                userId,
                key,
                utc(now),
            ).firstOrNull()

    /**
     * 점유한 행에 처음 응답을 저장한다.
     *
     * 점유 시간이 지나 정리 작업이 행을 지웠으면 다시 넣는다. 다른 요청이 키를 가져갔으면 아무것도 바꾸지 않고 `false`
     */
    fun complete(
        userId: String,
        key: String,
        claimToken: String,
        requestHash: String,
        response: StoredResponse,
        now: Instant,
        expiresAt: Instant,
    ): Boolean =
        jdbcTemplate.update(
            """
            INSERT INTO idempotency_keys
                (user_id, idempotency_key, request_hash, claim_token, status_code, content_type, location, body, expires_at, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (user_id, idempotency_key) DO UPDATE
            SET status_code  = EXCLUDED.status_code,
                content_type = EXCLUDED.content_type,
                location     = EXCLUDED.location,
                body         = EXCLUDED.body,
                expires_at   = EXCLUDED.expires_at
            WHERE idempotency_keys.claim_token = EXCLUDED.claim_token AND idempotency_keys.status_code IS NULL
            """.trimIndent(),
            userId,
            key,
            requestHash,
            claimToken,
            response.status,
            response.contentType,
            response.location,
            response.body,
            utc(expiresAt),
            utc(now),
        ) == 1

    /** 점유한 처리 중 행을 지워 같은 키로 다시 시도할 수 있게 한다 */
    fun release(
        userId: String,
        key: String,
        claimToken: String,
    ) {
        jdbcTemplate.update(
            "DELETE FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ? AND claim_token = ? AND status_code IS NULL",
            userId,
            key,
            claimToken,
        )
    }

    fun deleteExpired(now: Instant): Int = jdbcTemplate.update("DELETE FROM idempotency_keys WHERE expires_at <= ?", utc(now))

    // pgjdbc는 Instant를 바로 받지 못해 OffsetDateTime으로 바꿔 넘긴다
    private fun utc(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)
}
