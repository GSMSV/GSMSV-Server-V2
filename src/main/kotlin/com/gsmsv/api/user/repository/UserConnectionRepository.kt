package com.gsmsv.api.user.repository

import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.domain.UserConnection
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface UserConnectionRepository : JpaRepository<UserConnection, Long> {
    fun findByProviderAndExternalUserId(
        provider: ConnectionProvider,
        externalUserId: String,
    ): UserConnection?

    fun existsByUserIdAndProvider(
        userId: String,
        provider: ConnectionProvider,
    ): Boolean

    @Modifying
    @Query(
        value = """
            INSERT INTO user_connections (user_id, provider, external_user_id, display_name, connected_at)
            VALUES (:userId, :provider, :externalUserId, :displayName, :connectedAt)
            ON CONFLICT DO NOTHING
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("userId") userId: String,
        @Param("provider") provider: String,
        @Param("externalUserId") externalUserId: String,
        @Param("displayName") displayName: String,
        @Param("connectedAt") connectedAt: Instant,
    ): Int

    @Modifying
    @Query("delete from UserConnection connection where connection.userId = :userId and connection.provider = :provider")
    fun deleteConnection(
        @Param("userId") userId: String,
        @Param("provider") provider: ConnectionProvider,
    ): Int
}
