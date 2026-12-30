package com.gsmsv.api.app.domain

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.lifecycle.ExpiringResource
import com.gsmsv.api.global.lifecycle.LifecycleStatus
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.OneToMany
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "apps")
class App(
    @Id
    @Column(length = 16, nullable = false)
    override val id: String,
    initialName: String,
    initialOwner: Owner,
    @Column(name = "created_by", nullable = false, length = 17, updatable = false)
    val createdByUserId: String,
    initialExpiresAt: Instant,
    initialCreatedAt: Instant = Instant.now(),
) : ExpiringResource {
    @Column(nullable = false, length = 30)
    final override var name: String = normalizeName(initialName)
        private set

    @Column(name = "expires_at", nullable = false)
    final override var expiresAt: Instant = initialExpiresAt
        private set

    @Enumerated(EnumType.STRING)
    @Column(name = "owner_type", nullable = false, length = 4, updatable = false)
    private val ownerType: AppOwnerType =
        when (initialOwner) {
            is Owner.User -> AppOwnerType.USER
            is Owner.Team -> AppOwnerType.TEAM
        }

    @Column(name = "owner_id", nullable = false, length = 17, updatable = false)
    private val ownerId: String = initialOwner.id

    @Column(nullable = false, columnDefinition = "text")
    final var status: String = "creating"
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    @OneToMany(mappedBy = "app", cascade = [CascadeType.PERSIST, CascadeType.MERGE])
    private val mutableEnvironments: MutableList<AppEnvironment> = mutableListOf()

    val environments: List<AppEnvironment>
        get() = mutableEnvironments.toList()

    override val owner: Owner
        get() =
            when (ownerType) {
                AppOwnerType.USER -> Owner.User(ownerId)
                AppOwnerType.TEAM -> Owner.Team(ownerId)
            }

    init {
        mutableEnvironments.add(AppEnvironment(IdGenerator.subResourceId(SubResourceType.ENVIRONMENT), this, "production"))
    }

    fun rename(name: String) {
        this.name = normalizeName(name)
    }

    /**
     * 앱 상태 이름은 `deleting`·`suspended` 말고는 후속 계약에서 정한다. 그래서 둘·`failed`가 아닌 앱은 모두 사용 중으로 본다.
     * 지금은 만들기를 끝내는 단계가 없어 앱이 `creating`에 머물기 때문이다
     */
    override val lifecycleStatus: LifecycleStatus
        get() =
            when (status) {
                STATUS_DELETING -> LifecycleStatus.DELETING
                STATUS_SUSPENDED -> LifecycleStatus.SUSPENDED
                STATUS_FAILED -> LifecycleStatus.FAILED
                else -> LifecycleStatus.ACTIVE
            }

    /** 만료로 정지된 앱. 배포 등 사용자 동작을 막는다 (409 `APP_SUSPENDED`) */
    val isSuspended: Boolean
        get() = status == STATUS_SUSPENDED

    /** 만료 정지 (Contracts-V2 기능별 정책 8번). 모든 서비스·환경을 멈추는 일은 부르는 쪽이 한다 */
    fun suspend() {
        check(lifecycleStatus == LifecycleStatus.ACTIVE) { "사용 중인 앱만 정지할 수 있습니다." }
        status = STATUS_SUSPENDED
    }

    /** 사용 기간을 늘린다. 정지 중이면 사용 중으로 돌아간다 */
    fun extend(newExpiresAt: Instant) {
        check(status != STATUS_DELETING) { "삭제 중인 앱은 연장할 수 없습니다." }
        require(newExpiresAt.isAfter(expiresAt)) { "만료 시각은 앞으로만 늘릴 수 있습니다." }
        expiresAt = newExpiresAt
        if (status == STATUS_SUSPENDED) {
            status = STATUS_ACTIVE
        }
    }

    /** 지난 삭제 작업이 실패해 `deleting`에 남은 앱도 다시 시작할 수 있다. 삭제 작업이 아직 끝나지 않았는지는 service가 본다 (#231) */
    fun beginDeletion() {
        status = STATUS_DELETING
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }

    companion object {
        private const val STATUS_ACTIVE = "active"
        private const val STATUS_SUSPENDED = "suspended"
        private const val STATUS_DELETING = "deleting"
        private const val STATUS_FAILED = "failed"

        private fun normalizeName(name: String): String {
            val normalized = name.trim()
            require(normalized.codePointCount(0, normalized.length) in 1..30) {
                "앱 이름은 앞뒤 공백을 제거한 뒤 1~30자여야 합니다."
            }
            return normalized
        }
    }
}
