package com.gsmsv.api.vm.domain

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
 * 사용자가 만든 가상 머신 1대 (인스턴스 6번). GRN이 있는 서비스 자원이다.
 *
 * 소유자는 만든 뒤 바꾸지 않는다. 사양은 사양 변경 작업이 끝난 뒤 가상화 서버의 실제 값으로만 바꾼다 ([applySpec]).
 * 삭제해도 행은 지우지 않고 [deletedAt]만 남긴다.
 * 전원·CPU·메모리 사용률·가동 시간은 저장하지 않는다.
 * 초기 비밀번호는 암호화한 값만 가진다. 평문은 이 객체 밖에서 암호화한 뒤 넘긴다.
 */
@Entity
@Table(name = "vms")
class Vm(
    @Id
    @Column(length = 15, nullable = false)
    override val id: String,
    initialName: String,
    purpose: String?,
    @Column(name = "owner_type", nullable = false, updatable = false, length = 8)
    @Enumerated(EnumType.STRING)
    private val ownerType: OwnerType,
    @Column(name = "owner_id", nullable = false, updatable = false, length = 17)
    private val ownerId: String,
    @Column(nullable = false, updatable = false, length = 64)
    val image: String,
    vcpu: Int,
    ramGb: Int,
    ssdGb: Int,
    @Column(name = "initial_username", nullable = false, updatable = false, length = 32)
    val initialUsername: String,
    @Column(name = "initial_password_encrypted", nullable = false, updatable = false, columnDefinition = "text")
    val initialPasswordEncrypted: String,
    @Column(name = "created_by", nullable = false, updatable = false, length = 17)
    val createdBy: String,
    /** VM이 있는 Proxmox 노드. 운영 정보라 사용자 응답에 넣지 않는다. v1에서 옮겨 온 VM은 모를 수 있다 */
    @Column(updatable = false, length = 63)
    val node: String? = null,
    /** Proxmox VM 번호. 운영 정보라 사용자 응답에 넣지 않는다 */
    @Column(updatable = false)
    val vmid: Int? = null,
    initialInternalIp: String? = null,
    initialExpiresAt: Instant,
    initialCreatedAt: Instant = Instant.now(),
) : ExpiringResource {
    @Column(nullable = false, columnDefinition = "text")
    final override var name: String = initialName
        private set

    @Column(columnDefinition = "text")
    final var purpose: String? = purpose
        private set

    @Column(nullable = false)
    final var vcpu: Int = vcpu
        private set

    @Column(name = "ram_gb", nullable = false)
    final var ramGb: Int = ramGb
        private set

    @Column(name = "ssd_gb", nullable = false)
    final var ssdGb: Int = ssdGb
        private set

    /**
     * 접수했지만 아직 끝나지 않은 사양 변경의 목표 값. 끝나지 않은 동안 한도는 지금 값과 이 값 중 큰 쪽으로 센다.
     * 그래야 작업이 끝나기 전에 같은 소유자의 다른 요청이 같은 여유를 두 번 쓰지 못한다
     */
    @Column(name = "pending_vcpu")
    final var pendingVcpu: Int? = null
        private set

    @Column(name = "pending_ram_gb")
    final var pendingRamGb: Int? = null
        private set

    @Column(name = "pending_ssd_gb")
    final var pendingSsdGb: Int? = null
        private set

    @Column(name = "internal_ip", length = 45)
    final var internalIp: String? = initialInternalIp
        private set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    final var status: VmStatus = VmStatus.CREATING
        private set

    /** 만들지 못했던 VM인지. 실패 뒤 삭제를 시작해 `DELETING`이 되어도 한도에 다시 세지 않으려고 남긴다 */
    @Column(name = "creation_failed", nullable = false)
    final var creationFailed: Boolean = false
        private set

    /** Go가 보고한 cloud-init 완료 여부를 저장한 값이다. 목록·상세가 같은 값을 쓴다 */
    @Column(nullable = false)
    final var initialized: Boolean = false
        private set

    /**
     * 낙관적 잠금. 로더가 돌려준 분리된 VM을 저장할 때 폴러·완료 처리·다른 요청이 그 사이 바꾼 값을 덮어쓰지 않게 한다.
     * 늦게 커밋하는 쪽이 실패한다. 처음 저장할 때 DB가 채운다
     */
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

    override val owner: Owner
        get() =
            when (ownerType) {
                OwnerType.USER -> Owner.User(ownerId)
                OwnerType.TEAM -> Owner.Team(ownerId)
            }

    fun rename(name: String) {
        this.name = name
    }

    fun changePurpose(purpose: String) {
        this.purpose = purpose
    }

    /** 전원 동작을 막는 이유. 막지 않으면 null이다. 끝나지 않은 작업은 이 객체가 모르므로 service가 따로 본다 */
    fun powerBlock(action: VmPowerAction): VmBlock? =
        when {
            status == VmStatus.CREATING || status == VmStatus.FAILED -> VmBlock.NOT_READY
            status != VmStatus.ACTIVE && status != VmStatus.SUSPENDED -> VmBlock.WRONG_STATE
            status == VmStatus.SUSPENDED && action.startsVm -> VmBlock.EXPIRED
            !initialized && action.stopsVm -> VmBlock.INITIALIZING
            else -> null
        }

    /** 사양 변경을 막는 이유. 사용 중인 VM만 바꾼다 */
    fun resizeBlock(): VmBlock? =
        when (status) {
            VmStatus.ACTIVE -> null
            VmStatus.CREATING, VmStatus.FAILED -> VmBlock.NOT_READY
            VmStatus.SUSPENDED -> VmBlock.EXPIRED
            VmStatus.DELETING, VmStatus.DELETED -> VmBlock.WRONG_STATE
        }

    /** 사양 변경을 접수한다. 실제 사양은 작업이 끝난 뒤 [applySpec]으로 바꾼다 */
    fun requestResize(
        vcpu: Int,
        ramGb: Int,
        ssdGb: Int,
    ) {
        check(resizeBlock() == null) { "사용 중인 VM만 사양을 바꿀 수 있습니다." }
        require(ssdGb >= this.ssdGb) { "SSD는 줄일 수 없습니다." }
        pendingVcpu = vcpu
        pendingRamGb = ramGb
        pendingSsdGb = ssdGb
    }

    /** 사양 변경 작업이 끝났을 때 가상화 서버가 보고한 실제 사양으로 맞춘다. 성공·실패와 관계없이 접수한 목표 값은 지운다 */
    fun applySpec(
        vcpu: Int,
        ramGb: Int,
        ssdGb: Int,
    ) {
        this.vcpu = vcpu
        this.ramGb = ramGb
        this.ssdGb = ssdGb
        clearPendingSpec()
    }

    /** 실제 사양을 읽지 못했을 때(가상화 서버에 VM이 없다 등) 접수한 목표 값만 지운다 */
    fun clearPendingSpec() {
        pendingVcpu = null
        pendingRamGb = null
        pendingSsdGb = null
    }

    /** VM을 만들고 내부 IP를 받았을 때 */
    fun markActive(internalIp: String) {
        check(status == VmStatus.CREATING) { "만드는 중인 VM만 사용 중으로 바꿀 수 있습니다." }
        this.internalIp = internalIp
        status = VmStatus.ACTIVE
    }

    /** 만들 때 정한 내부 IP 그대로 사용 중으로 바꾼다 (VM 만들기 작업이 끝났을 때) */
    fun markActive() {
        val ip = checkNotNull(internalIp) { "내부 IP가 정해지지 않은 VM입니다." }
        markActive(ip)
    }

    fun markFailed() {
        check(status == VmStatus.CREATING) { "만드는 중인 VM만 실패로 바꿀 수 있습니다." }
        status = VmStatus.FAILED
        creationFailed = true
    }

    fun markInitialized() {
        initialized = true
    }

    override val lifecycleStatus: LifecycleStatus
        get() =
            when (status) {
                VmStatus.ACTIVE -> LifecycleStatus.ACTIVE
                VmStatus.SUSPENDED -> LifecycleStatus.SUSPENDED
                VmStatus.FAILED -> LifecycleStatus.FAILED
                VmStatus.DELETING -> LifecycleStatus.DELETING
                VmStatus.CREATING, VmStatus.DELETED -> LifecycleStatus.BUSY
            }

    /** 만료 정지 */
    fun suspend() {
        check(status == VmStatus.ACTIVE) { "사용 중인 VM만 정지할 수 있습니다." }
        status = VmStatus.SUSPENDED
    }

    /** 사용 기간을 늘린다. 정지 중이면 사용 중으로 돌아간다 */
    fun extend(newExpiresAt: Instant) {
        check(status == VmStatus.ACTIVE || status == VmStatus.SUSPENDED) {
            "사용 중이거나 정지된 VM만 연장할 수 있습니다."
        }
        require(newExpiresAt.isAfter(expiresAt)) { "만료 시각은 앞으로만 늘릴 수 있습니다." }
        expiresAt = newExpiresAt
        if (status == VmStatus.SUSPENDED) {
            status = VmStatus.ACTIVE
        }
    }

    /** 지난 삭제 작업이 실패해 `DELETING`에 남은 VM도 다시 시작할 수 있다 */
    fun startDeleting() {
        check(status in DELETABLE) { "이 상태의 VM은 삭제를 시작할 수 없습니다." }
        status = VmStatus.DELETING
    }

    /** 가상화 서버의 VM을 지운 뒤 삭제 표시를 남긴다. 행은 지우지 않는다 */
    fun markDeleted(at: Instant = Instant.now()) {
        check(status == VmStatus.DELETING) { "삭제 중인 VM만 삭제됨으로 바꿀 수 있습니다." }
        status = VmStatus.DELETED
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
        private val DELETABLE = setOf(VmStatus.ACTIVE, VmStatus.SUSPENDED, VmStatus.FAILED, VmStatus.DELETING)

        fun create(
            id: String,
            name: String,
            purpose: String?,
            owner: Owner,
            image: String,
            vcpu: Int,
            ramGb: Int,
            ssdGb: Int,
            initialUsername: String,
            initialPasswordEncrypted: String,
            createdBy: String,
            expiresAt: Instant,
            placement: VmPlacement? = null,
        ): Vm =
            Vm(
                id = id,
                initialName = name,
                purpose = purpose,
                ownerType =
                    when (owner) {
                        is Owner.User -> OwnerType.USER
                        is Owner.Team -> OwnerType.TEAM
                    },
                ownerId = owner.id,
                image = image,
                vcpu = vcpu,
                ramGb = ramGb,
                ssdGb = ssdGb,
                initialUsername = initialUsername,
                initialPasswordEncrypted = initialPasswordEncrypted,
                createdBy = createdBy,
                node = placement?.node,
                vmid = placement?.vmid,
                initialInternalIp = placement?.internalIp,
                initialExpiresAt = expiresAt,
            )
    }
}

/** 새 VM을 둘 곳. 셋 다 Server가 고른다 (Contracts-V2 `policies/kotlin-go-boundary.md` 4장) */
data class VmPlacement(
    val node: String,
    val vmid: Int,
    val internalIp: String,
)

/** 전원 제어 동작 (Contracts-V2 `openapi/vm.yaml` 4.10) */
enum class VmPowerAction(
    val value: String,
    /** 만료로 정지된 VM에서 막는다 */
    val startsVm: Boolean,
    /** 초기 설정 중에 막는다. 초기 설정 중에 끄면 VM이 망가질 수 있다 */
    val stopsVm: Boolean,
) {
    START("start", startsVm = true, stopsVm = false),
    STOP("stop", startsVm = false, stopsVm = true),
    SHUTDOWN("shutdown", startsVm = false, stopsVm = true),
    REBOOT("reboot", startsVm = true, stopsVm = true),
    ;

    companion object {
        fun fromValue(value: String): VmPowerAction? = entries.find { it.value == value }
    }
}

/** VM 상태 때문에 동작을 할 수 없는 이유. service가 오류 code로 바꾼다 */
enum class VmBlock {
    /** 만드는 중이거나 만들지 못했다 */
    NOT_READY,

    /** 만료로 정지됐다 */
    EXPIRED,

    /** 첫 부팅 초기 설정이 끝나지 않았다 */
    INITIALIZING,

    /** 삭제 중이거나 지워졌다 */
    WRONG_STATE,
}
