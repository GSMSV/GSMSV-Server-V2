package com.gsmsv.api.app.domain

import com.gsmsv.api.global.authorization.SubResource
import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.ElementCollection
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.OrderColumn
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "app_services")
class AppService(
    @Id
    @Column(length = 16, nullable = false)
    override val id: String,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "app_id", nullable = false, updatable = false)
    val app: App,
    initialName: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "service_type", nullable = false, updatable = false, length = 8)
    val type: AppServiceType,
    initialSource: AppServiceSource,
    initialStartCommand: String? = null,
    initialIsPublic: Boolean = false,
    initialHealthcheckPath: String? = null,
    initialPreDeployCommand: String? = null,
    initialPreDeployTimeoutSec: Int = 600,
    initialCreatedAt: Instant = Instant.now(),
) : SubResource {
    @Column(nullable = false, length = 30)
    final var name: String = normalizeName(initialName)
        private set

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    final var status: AppServiceStatus = AppServiceStatus.ACTIVE
        private set

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 8)
    private var sourceType: AppServiceSourceType = sourceTypeOf(initialSource)

    @Column(name = "connection_id", length = 16)
    private var connectionId: String? = (initialSource as? AppServiceSource.Github)?.connectionId

    @Column(name = "repo", columnDefinition = "text")
    private var repo: String? = (initialSource as? AppServiceSource.Github)?.repo

    @Column(name = "root_dir", columnDefinition = "text")
    private var rootDir: String? = (initialSource as? AppServiceSource.Github)?.rootDir

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "app_service_watch_paths", joinColumns = [JoinColumn(name = "service_id")])
    @OrderColumn(name = "path_order")
    @Column(name = "path", nullable = false, columnDefinition = "text")
    private val watchPaths: MutableList<String> =
        (initialSource as? AppServiceSource.Github)?.watchPaths?.toMutableList() ?: mutableListOf()

    @Column(name = "image", columnDefinition = "text")
    private var image: String? = (initialSource as? AppServiceSource.Image)?.image

    @Column(name = "registry_address", columnDefinition = "text")
    private var registryAddress: String? = (initialSource as? AppServiceSource.Image)?.registryAuth?.registryAddress

    @Column(name = "registry_auth_encrypted", columnDefinition = "text")
    private var registryAuthEncrypted: String? = (initialSource as? AppServiceSource.Image)?.registryAuth?.ciphertext

    @Column(name = "start_command", columnDefinition = "text")
    final var startCommand: String? = initialStartCommand
        private set

    @Column(name = "is_public", nullable = false)
    final var isPublic: Boolean = initialIsPublic
        private set

    @Column(name = "healthcheck_path", columnDefinition = "text")
    final var healthcheckPath: String? = initialHealthcheckPath
        private set

    @Column(name = "pre_deploy_command", columnDefinition = "text")
    final var preDeployCommand: String? = initialPreDeployCommand
        private set

    @Column(name = "pre_deploy_timeout_sec", nullable = false)
    final var preDeployTimeoutSec: Int = initialPreDeployTimeoutSec
        private set

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = initialCreatedAt

    @Column(name = "updated_at", nullable = false)
    final var updatedAt: Instant = initialCreatedAt
        private set

    override val parentId: String
        get() = app.id

    val source: AppServiceSource
        get() =
            when (sourceType) {
                AppServiceSourceType.GITHUB -> {
                    AppServiceSource.Github(
                        checkNotNull(connectionId),
                        checkNotNull(repo),
                        rootDir,
                        watchPaths.toList(),
                    )
                }

                AppServiceSourceType.IMAGE -> {
                    AppServiceSource.Image(
                        checkNotNull(image),
                        registryAuthEncrypted?.let { EncryptedRegistryAuth(checkNotNull(registryAddress), it) },
                    )
                }

                AppServiceSourceType.ARCHIVE -> {
                    AppServiceSource.Archive
                }
            }

    init {
        require(type == AppServiceType.WEB || !isPublic) { "워커는 공개 주소를 사용할 수 없습니다." }
        require(preDeployTimeoutSec in 1..1800) { "배포 전 명령 제한 시간이 올바르지 않습니다." }
        val path = healthcheckPath
        require(path == null || path.startsWith("/")) { "상태 확인 경로가 올바르지 않습니다." }
    }

    fun rename(name: String) {
        this.name = normalizeName(name)
    }

    fun changeStartCommand(value: String?) {
        startCommand = value
    }

    fun changeHealthcheckPath(value: String?) {
        require(value == null || value.startsWith("/")) { "상태 확인 경로가 올바르지 않습니다." }
        healthcheckPath = value
    }

    fun changePreDeployCommand(value: String?) {
        preDeployCommand = value
    }

    fun changePreDeployTimeoutSec(value: Int) {
        require(value in 1..1800) { "배포 전 명령 제한 시간이 올바르지 않습니다." }
        preDeployTimeoutSec = value
    }

    fun changePublic(value: Boolean) {
        require(type == AppServiceType.WEB || !value) { "워커는 공개 주소를 사용할 수 없습니다." }
        isPublic = value
    }

    /** 소스 전체를 바꾼다. 이미지가 아닌 종류로 바뀌면 레지스트리 정보도 함께 지워진다 */
    fun changeSource(newSource: AppServiceSource) {
        sourceType = sourceTypeOf(newSource)
        connectionId = (newSource as? AppServiceSource.Github)?.connectionId
        repo = (newSource as? AppServiceSource.Github)?.repo
        rootDir = (newSource as? AppServiceSource.Github)?.rootDir
        watchPaths.clear()
        watchPaths.addAll((newSource as? AppServiceSource.Github)?.watchPaths.orEmpty())
        image = (newSource as? AppServiceSource.Image)?.image
        registryAddress = (newSource as? AppServiceSource.Image)?.registryAuth?.registryAddress
        registryAuthEncrypted = (newSource as? AppServiceSource.Image)?.registryAuth?.ciphertext
    }

    fun beginDeletion() {
        check(status == AppServiceStatus.ACTIVE) { "삭제 중인 서비스입니다." }
        status = AppServiceStatus.DELETING
    }

    @PreUpdate
    fun updateTimestamp() {
        updatedAt = Instant.now()
    }

    private companion object {
        fun sourceTypeOf(source: AppServiceSource): AppServiceSourceType =
            when (source) {
                is AppServiceSource.Github -> AppServiceSourceType.GITHUB
                is AppServiceSource.Image -> AppServiceSourceType.IMAGE
                AppServiceSource.Archive -> AppServiceSourceType.ARCHIVE
            }

        fun normalizeName(name: String): String {
            val normalized = name.trim()
            require(normalized.codePointCount(0, normalized.length) in 1..30) { "서비스 이름은 1~30자여야 합니다." }
            return normalized
        }
    }
}

enum class AppServiceSourceType {
    GITHUB,
    IMAGE,
    ARCHIVE,
}
