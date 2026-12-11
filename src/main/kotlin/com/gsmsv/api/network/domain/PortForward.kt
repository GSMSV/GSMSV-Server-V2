package com.gsmsv.api.network.domain

import com.gsmsv.api.global.authorization.SubResource
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

/**
 * VM 1대의 포트포워딩 (Network 5.6~5.9). 부모 VM 아래의 하위 자원(`port-…`)이다.
 *
 * DB가 진실이다 (23번 9장). 게이트웨이에는 VM의 행 전체를 포트 집합으로 보내고, 룰 식별값은 [id]다.
 * 외부 포트는 전체 서비스에서 하나만 쓸 수 있다 (유니크 제약). 만드는 방법은 [createCustom], [createDefault]뿐이다.
 */
@Entity
@Table(name = "port_forwards")
class PortForward private constructor(
    @Id
    @Column(length = 13, nullable = false)
    override val id: String,
    @Column(name = "vm_id", nullable = false, updatable = false, length = 15)
    val vmId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 6)
    val kind: PortForwardKind,
    @Column(name = "external_port", nullable = false, updatable = false)
    val externalPort: Int,
    @Column(name = "internal_port", nullable = false, updatable = false)
    val internalPort: Int,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 3)
    val protocol: PortForwardProtocol,
    @Column(name = "allowed_source", updatable = false, length = 49)
    val allowedSource: String?,
    @Column(updatable = false, length = 200)
    val description: String?,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : SubResource {
    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 8)
    final var syncStatus: SyncStatus = SyncStatus.PENDING
        private set

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = createdAt
        private set

    override val parentId: String
        get() = vmId

    /** 게이트웨이가 이 포트가 든 VM의 포트 집합 전체를 반영했을 때 */
    fun markSynced() {
        syncStatus = SyncStatus.SYNCED
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }

    companion object {
        /** 사용자가 추가하는 커스텀 포트. 외부 포트는 서비스가 커스텀 범위에서 골라 넘긴다 */
        fun createCustom(
            id: String,
            vmId: String,
            externalPort: Int,
            internalPort: Int,
            protocol: PortForwardProtocol,
            allowedSource: String?,
            description: String?,
            createdAt: Instant = Instant.now(),
        ) = PortForward(id, vmId, PortForwardKind.CUSTOM, externalPort, internalPort, protocol, allowedSource, description, createdAt)

        /** VM에 딸린 기본 포트(SSH·HTTP·SVC). TCP이고 접속 출처 제한이 없다 */
        fun createDefault(
            id: String,
            vmId: String,
            kind: PortForwardKind,
            externalPort: Int,
            internalPort: Int,
            createdAt: Instant = Instant.now(),
        ): PortForward {
            require(kind != PortForwardKind.CUSTOM) { "기본 포트 종류가 아닙니다: $kind" }
            return PortForward(id, vmId, kind, externalPort, internalPort, PortForwardProtocol.TCP, null, null, createdAt)
        }
    }
}

/** 응답에는 소문자로 나간다 (`ssh`, `http`, `svc`, `custom`) */
enum class PortForwardKind {
    SSH,
    HTTP,
    SVC,
    CUSTOM,
    ;

    val wire: String
        get() = name.lowercase()
}

/** 응답·요청에는 소문자로 오간다 (`tcp`, `udp`) */
enum class PortForwardProtocol {
    TCP,
    UDP,
    ;

    val wire: String
        get() = name.lowercase()

    companion object {
        fun fromWire(value: String): PortForwardProtocol = entries.first { it.wire == value }
    }
}
