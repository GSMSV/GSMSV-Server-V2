package com.gsmsv.api.user.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant

@Entity
@Table(
    name = "user_connections",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_user_connections_user_provider", columnNames = ["user_id", "provider"]),
        UniqueConstraint(name = "uk_user_connections_provider_external", columnNames = ["provider", "external_user_id"]),
    ],
)
class UserConnection(
    @Column(name = "user_id", nullable = false, length = 17, updatable = false)
    val userId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    val provider: ConnectionProvider,
    @Column(name = "external_user_id", nullable = false, length = 64, updatable = false)
    val externalUserId: String,
    @Column(name = "display_name", nullable = false, length = 255)
    val displayName: String,
    @Column(name = "connected_at", nullable = false, updatable = false)
    val connectedAt: Instant = Instant.now(),
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(insertable = false, updatable = false)
    val id: Long? = null
}
