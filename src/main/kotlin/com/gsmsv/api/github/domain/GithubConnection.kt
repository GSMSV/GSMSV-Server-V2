package com.gsmsv.api.github.domain

import com.gsmsv.api.global.authorization.GithubConnectionRecord
import com.gsmsv.api.global.authorization.OwnedResource
import com.gsmsv.api.global.authorization.Owner
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

/**
 * GitHub 앱 설치 연결. GRN이 없고 소유자(개인 또는 팀) id와 함께 쓴다 (Contracts-V2 `openapi/github.yaml`).
 *
 * [installationId]·[githubLogin]·[githubAccountType]은 콜백이 검증을 마쳐야 채워진다 (`connecting`일 때는 null).
 */
@Entity
@Table(name = "github_connections")
class GithubConnection(
    @Id
    @Column(length = 16, nullable = false)
    override val id: String,
    initialOwner: Owner,
    @Column(name = "connected_by", nullable = false, updatable = false, length = 17)
    override val connectedByUserId: String,
    initialCreatedAt: Instant = Instant.now(),
) : OwnedResource,
    GithubConnectionRecord {
    @Enumerated(EnumType.STRING)
    @Column(name = "owner_type", nullable = false, updatable = false, length = 4)
    private val ownerType: GithubConnectionOwnerType =
        when (initialOwner) {
            is Owner.User -> GithubConnectionOwnerType.USER
            is Owner.Team -> GithubConnectionOwnerType.TEAM
        }

    @Column(name = "owner_id", nullable = false, updatable = false, length = 17)
    private val ownerId: String = initialOwner.id

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    final var status: GithubConnectionStatus = GithubConnectionStatus.CONNECTING
        private set

    @Column(name = "installation_id")
    final var installationId: String? = null
        private set

    @Column(name = "github_login")
    final var githubLogin: String? = null
        private set

    @Enumerated(EnumType.STRING)
    @Column(name = "github_account_type", length = 12)
    final var githubAccountType: GithubAccountType? = null
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    override val owner: Owner
        get() =
            when (ownerType) {
                GithubConnectionOwnerType.USER -> Owner.User(ownerId)
                GithubConnectionOwnerType.TEAM -> Owner.Team(ownerId)
            }

    /** 콜백 검증 성공. `connecting`일 때만 부를 수 있다 */
    fun confirmConnected(
        installationId: String,
        githubLogin: String,
        githubAccountType: GithubAccountType,
    ) {
        check(status == GithubConnectionStatus.CONNECTING) { "연결 시도 중이 아닙니다." }
        this.installationId = installationId
        this.githubLogin = githubLogin
        this.githubAccountType = githubAccountType
        status = GithubConnectionStatus.CONNECTED
    }

    /** 콜백 검증 실패, 또는 5분 안에 끝나지 않음. `connecting`일 때만 부를 수 있다 */
    fun markFailed() {
        check(status == GithubConnectionStatus.CONNECTING) { "연결 시도 중이 아닙니다." }
        status = GithubConnectionStatus.FAILED
    }

    /** 같은 설치로 이미 연결된 다른 자리표시 연결에 흡수될 때 쓴다. `connecting`일 때만 부를 수 있다 */
    fun absorb(
        installationId: String,
        githubLogin: String,
        githubAccountType: GithubAccountType,
    ) = confirmConnected(installationId, githubLogin, githubAccountType)

    /**
     * 다시 연결 시작. `failed`·`suspended`·`disconnected`일 때만 부를 수 있다.
     *
     * `suspended`·`disconnected`로 바꾸는 GitHub 웹훅 수신은 이 PR 범위 밖이다(후속 계약,
     * Contracts-V2 `openapi/github.yaml` "GitHub 쪽 설치 상태 변화" 문단). 그 전까지는 `connecting`·`connected`·
     * `failed`만 실제로 쓰인다.
     */
    fun beginReconnect() {
        check(
            status == GithubConnectionStatus.FAILED ||
                status == GithubConnectionStatus.SUSPENDED ||
                status == GithubConnectionStatus.DISCONNECTED,
        ) { "다시 연결할 수 없는 상태입니다." }
        status = GithubConnectionStatus.CONNECTING
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }

    companion object {
        fun start(
            id: String,
            owner: Owner,
            connectedByUserId: String,
        ) = GithubConnection(id, owner, connectedByUserId)
    }
}
