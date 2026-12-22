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
 * VM 1대에 연결한 HTTPS 도메인 (Network 5.10~5.13). 부모 VM 아래의 하위 자원(`domain-…`)이다.
 *
 * DB가 진실이다 (23번 9장). 게이트웨이 라우트는 이 표의 행 전체로 만들고, 라우트 식별값은 [id]다.
 * 서브도메인은 전체 서비스에서 하나만 쓸 수 있다 (유니크 제약).
 */
@Entity
@Table(name = "https_domains")
class HttpsDomain(
    @Id
    @Column(length = 15, nullable = false)
    override val id: String,
    @Column(name = "vm_id", nullable = false, updatable = false, length = 15)
    val vmId: String,
    initialSubdomain: String,
    initialInternalPort: Int,
    initialCreatedAt: Instant = Instant.now(),
) : SubResource {
    @Column(nullable = false, length = 63)
    final var subdomain: String = initialSubdomain
        private set

    @Column(name = "internal_port", nullable = false)
    final var internalPort: Int = initialInternalPort
        private set

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 8)
    final var syncStatus: SyncStatus = SyncStatus.PENDING
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    override val parentId: String
        get() = vmId

    /**
     * 서브도메인이나 내부 포트를 바꾼다 (5.12). `null`인 칸은 그대로 둔다. [id]는 바꾸지 않는다 (23번 4.11).
     * 바뀐 내용은 게이트웨이에 다시 반영해야 하므로 `pending`으로 돌린다. 바뀐 게 없으면 상태도 그대로 둔다
     *
     * @return 바뀐 칸이 있으면 true
     */
    fun change(
        subdomain: String?,
        internalPort: Int?,
    ): Boolean {
        val changed = (subdomain != null && subdomain != this.subdomain) || (internalPort != null && internalPort != this.internalPort)
        if (!changed) return false
        subdomain?.let { this.subdomain = it }
        internalPort?.let { this.internalPort = it }
        syncStatus = SyncStatus.PENDING
        return true
    }

    /** 수정한 값을 게이트웨이에 반영하지 못했을 때 수정 전 값으로 되돌린다. 게이트웨이에는 수정 전 라우트가 있으므로 반영 상태도 함께 되돌린다 */
    fun restore(
        subdomain: String,
        internalPort: Int,
        syncStatus: SyncStatus,
    ) {
        this.subdomain = subdomain
        this.internalPort = internalPort
        this.syncStatus = syncStatus
    }

    /** 게이트웨이가 이 도메인이 든 라우트 목록 전체를 반영했을 때 */
    fun markSynced() {
        syncStatus = SyncStatus.SYNCED
    }

    /** 게이트웨이에 반영한 라우트 목록에서 이 도메인이 빠졌을 때 (VM 삭제 중 등). 다시 들어가기 전까지 `pending`이다 */
    fun markUnrouted() {
        syncStatus = SyncStatus.PENDING
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }
}

/** 게이트웨이 반영 상태. 응답에는 소문자로 나간다 (`pending`, `synced`, `failed`) */
enum class SyncStatus {
    PENDING,
    SYNCED,
    FAILED,
    ;

    val wire: String
        get() = name.lowercase()
}
