package com.gsmsv.api.database.domain

import com.gsmsv.api.global.authorization.OwnedResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.lifecycle.ExpiringResource
import com.gsmsv.api.global.lifecycle.LifecycleStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant

/**
 * 공유 DB 서버 안의 database 1개와 그 계정 1개를 센 DB 자원 (24번 DBaaS).
 *
 * 서버 쪽 database·계정 이름은 [id]를 그대로 쓰고 사용자가 지은 [name]은 쓰지 않는다.
 * 소유자는 만든 뒤 바꾸지 않는다. 삭제해도 행은 지우지 않고 [deletedAt]만 남긴다.
 */
@Entity
@Table(name = "databases")
class Database(
    @Id
    @Column(length = 15, nullable = false)
    override val id: String,
    initialName: String,
    @Column(name = "owner_type", nullable = false, updatable = false, length = 8)
    @Enumerated(EnumType.STRING)
    private val ownerType: OwnerType,
    @Column(name = "owner_id", nullable = false, updatable = false, length = 17)
    private val ownerId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    val engine: DatabaseEngine,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    val isolation: DatabaseIsolation = DatabaseIsolation.SHARED,
    @Column(name = "max_connections", nullable = false, updatable = false)
    val maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
    @Column(name = "created_by", nullable = false, updatable = false, length = 17)
    val createdBy: String,
    initialExpiresAt: Instant,
    initialCreatedAt: Instant = Instant.now(),
) : ExpiringResource {
    init {
        require(isValidName(initialName)) { NAME_RULE_MESSAGE }
    }

    @Column(nullable = false)
    final override var name: String = initialName
        private set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    final var status: DatabaseStatus = DatabaseStatus.CREATING
        private set

    @Column(name = "write_locked", nullable = false)
    final var writeLocked: Boolean = false
        private set

    /** 낙관적 잠금. 같은 행을 동시에 바꾸면 늦게 커밋하는 쪽이 실패한다. 처음 저장할 때 DB가 채운다 */
    @Version
    @Column(nullable = false)
    final var version: Long? = null
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    @Column(name = "expires_at", nullable = false)
    final override var expiresAt: Instant = initialExpiresAt
        private set

    @Column(name = "deleted_at")
    final var deletedAt: Instant? = null
        private set

    /** 계정 비밀번호를 암호화한 값. 평문은 두지 않는다. 공유 DB 서버에 계정을 만들기 전에는 없다 */
    @Column(name = "password_encrypted", columnDefinition = "text")
    final var passwordEncrypted: String? = null
        private set

    /** 복원 중일 때만 있다. 요청을 받을 때 정한 복원 직전 백업 id로, 작업이 이 id로 덤프를 남긴다 (7.12) */
    @Column(name = "restore_pre_backup_id", length = 15)
    final var restorePreBackupId: String? = null
        private set

    /**
     * 삭제된 DB를 되살려 만든 DB일 때만 있다. 되살린 백업의 하위 자원 표기 `{삭제된 DB GRN}/{backup id}`다 (11.12).
     * 발급 작업이 database를 만든 뒤 이 백업을 넣는다
     */
    @Column(name = "recovered_from", length = 64, updatable = false)
    final var recoveredFrom: String? = null
        private set

    override val owner: Owner
        get() =
            when (ownerType) {
                OwnerType.USER -> Owner.User(ownerId)
                OwnerType.TEAM -> Owner.Team(ownerId)
            }

    fun rename(name: String) {
        require(isValidName(name)) { NAME_RULE_MESSAGE }
        this.name = name
    }

    /** 공유 DB 서버에 database와 계정을 다 만들었을 때 */
    fun markActive() {
        check(status == DatabaseStatus.CREATING) { "만드는 중인 DB만 사용 중으로 바꿀 수 있습니다." }
        status = DatabaseStatus.ACTIVE
    }

    fun markFailed() {
        check(status == DatabaseStatus.CREATING) { "만드는 중인 DB만 실패로 바꿀 수 있습니다." }
        status = DatabaseStatus.FAILED
    }

    override val lifecycleStatus: LifecycleStatus
        get() =
            when (status) {
                DatabaseStatus.ACTIVE -> LifecycleStatus.ACTIVE
                DatabaseStatus.SUSPENDED -> LifecycleStatus.SUSPENDED
                DatabaseStatus.FAILED -> LifecycleStatus.FAILED
                DatabaseStatus.DELETING -> LifecycleStatus.DELETING
                DatabaseStatus.CREATING, DatabaseStatus.RESTORING, DatabaseStatus.DELETED -> LifecycleStatus.BUSY
            }

    /** 만료 정지. 상태만 바꾸고, 계정 잠금은 부르는 쪽이 한다. 데이터는 남긴다 */
    fun suspend() {
        check(status == DatabaseStatus.ACTIVE) { "사용 중인 DB만 정지할 수 있습니다." }
        status = DatabaseStatus.SUSPENDED
    }

    /** 사용 기간을 늘린다. 정지 중이면 사용 중으로 돌아간다 */
    fun extend(newExpiresAt: Instant) {
        check(status == DatabaseStatus.ACTIVE || status == DatabaseStatus.SUSPENDED) {
            "사용 중이거나 정지된 DB만 연장할 수 있습니다."
        }
        require(newExpiresAt.isAfter(expiresAt)) { "만료 시각은 앞으로만 늘릴 수 있습니다." }
        expiresAt = newExpiresAt
        if (status == DatabaseStatus.SUSPENDED) {
            status = DatabaseStatus.ACTIVE
        }
    }

    /** 계정을 만들거나 비밀번호를 바꾼 뒤 암호화한 새 값을 남긴다 */
    fun changePassword(encrypted: String) {
        require(encrypted.isNotBlank()) { "암호화한 비밀번호가 비어 있습니다." }
        passwordEncrypted = encrypted
    }

    fun lockWrites() {
        writeLocked = true
    }

    fun unlockWrites() {
        writeLocked = false
    }

    /** 백업에서 복원을 시작한다. 사용 중인 DB만 복원한다 (7.12) */
    fun startRestoring(preRestoreBackupId: String) {
        check(status == DatabaseStatus.ACTIVE) { "사용 중인 DB만 복원할 수 있습니다." }
        status = DatabaseStatus.RESTORING
        restorePreBackupId = preRestoreBackupId
    }

    /** 복원 작업이 끝나면 성공·실패와 관계없이 사용 중으로 돌아간다 */
    fun finishRestoring() {
        check(status == DatabaseStatus.RESTORING) { "복원 중인 DB가 아닙니다." }
        status = DatabaseStatus.ACTIVE
        restorePreBackupId = null
    }

    /**
     * 만드는 중·복원 중이거나 삭제된 DB는 삭제를 시작할 수 없다.
     * 지난 삭제 작업이 실패해 `deleting`에 남은 DB는 다시 시작할 수 있다. 삭제 작업이 아직 끝나지 않았는지는 service가 본다 (#231)
     */
    val canStartDeleting: Boolean
        get() = status in DELETABLE

    fun startDeleting() {
        check(canStartDeleting) { "이 상태의 DB는 삭제를 시작할 수 없습니다." }
        status = DatabaseStatus.DELETING
    }

    /** 서버의 database와 계정을 지운 뒤 삭제 표시를 남긴다. 행은 지우지 않는다 */
    fun markDeleted(at: Instant = Instant.now()) {
        check(status == DatabaseStatus.DELETING) { "삭제 중인 DB만 삭제됨으로 바꿀 수 있습니다." }
        status = DatabaseStatus.DELETED
        deletedAt = at
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }

    enum class OwnerType {
        USER,
        TEAM,
    }

    companion object {
        /** 계정당 동시 연결 수 (24번 DBaaS 7장). 설정값으로 옮길 때까지 기본값으로 둔다 */
        const val DEFAULT_MAX_CONNECTIONS = 10

        private val NAME_LENGTH = 1..30

        /** 이름 규칙을 어겼을 때 사용자에게 보이는 문구. 발급(7.2·7.3)과 이름 수정(7.7)이 같이 쓴다 */
        const val NAME_RULE_MESSAGE = "DB 이름은 공백 제거 후 1~30자이고 제어 문자가 없어야 합니다."

        /**
         * 앞뒤 공백을 지운 뒤 1~30자(글자 기준)이고 제어 문자(줄바꿈·탭 등)가 없는지. 사용자 입력은 지운 값을 넘긴다.
         * 이름은 화면에 보이는 별명이라 같은 소유자 안에서 겹쳐도 된다 (#223)
         */
        fun isValidName(name: String): Boolean =
            name == name.trim() &&
                name.codePointCount(0, name.length) in NAME_LENGTH &&
                name.codePoints().noneMatch(Character::isISOControl)

        private val DELETABLE = setOf(DatabaseStatus.ACTIVE, DatabaseStatus.SUSPENDED, DatabaseStatus.FAILED, DatabaseStatus.DELETING)

        fun create(
            id: String,
            name: String,
            owner: Owner,
            engine: DatabaseEngine,
            createdBy: String,
            expiresAt: Instant,
            recoveredFrom: String? = null,
        ): Database =
            Database(
                id = id,
                initialName = name,
                ownerType =
                    when (owner) {
                        is Owner.User -> OwnerType.USER
                        is Owner.Team -> OwnerType.TEAM
                    },
                ownerId = owner.id,
                engine = engine,
                createdBy = createdBy,
                initialExpiresAt = expiresAt,
            ).also { it.recoveredFrom = recoveredFrom }
    }
}
