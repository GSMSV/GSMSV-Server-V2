package com.gsmsv.api.github.repository

import com.gsmsv.api.github.domain.GithubConnectionState
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * GitHub 연결 시작의 1회용 state(5분). 값은 해시([com.gsmsv.api.github.service.GithubConnectionStateService.sha256])로만 저장한다.
 *
 * 소모는 `DELETE ... RETURNING` 한 문장이라 찾기와 지우기가 갈라지지 않는다 ([com.gsmsv.api.auth.repository.LoginRecordRepository]와 같은 방식).
 */
@Repository
class GithubConnectionStateRepository(
    private val jdbcTemplate: JdbcTemplate,
) {
    fun save(
        stateHash: String,
        connectionId: String,
        redirect: String,
        now: Instant,
        expiresAt: Instant,
    ) {
        jdbcTemplate.update(
            "INSERT INTO github_connection_states (state_hash, connection_id, redirect, expires_at, created_at) VALUES (?, ?, ?, ?, ?)",
            stateHash,
            connectionId,
            redirect,
            utc(expiresAt),
            utc(now),
        )
    }

    /** 만료되지 않은 state를 지우면서 돌려준다. 없거나 이미 썼거나 만료됐으면 `null` */
    fun consume(
        stateHash: String,
        now: Instant,
    ): GithubConnectionState? =
        jdbcTemplate
            .query(
                "DELETE FROM github_connection_states WHERE state_hash = ? AND expires_at > ? RETURNING connection_id, redirect",
                { rs, _ -> GithubConnectionState(rs.getString("connection_id"), rs.getString("redirect")) },
                stateHash,
                utc(now),
            ).firstOrNull()

    /** 만료된 행을 지우고 지운 개수를 돌려준다 */
    fun deleteExpired(now: Instant): Int = jdbcTemplate.update("DELETE FROM github_connection_states WHERE expires_at <= ?", utc(now))

    // pgjdbc는 Instant를 바로 받지 못해 OffsetDateTime으로 바꿔 넘긴다
    private fun utc(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)
}
