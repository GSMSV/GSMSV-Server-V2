package com.gsmsv.api.app.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.MapsId
import jakarta.persistence.Table
import java.io.Serializable
import java.time.Instant

@Embeddable
data class AppCellId(
    @Column(name = "service_id", length = 16)
    val serviceId: String,
    @Column(name = "environment_id", length = 12)
    val environmentId: String,
) : Serializable

@Entity
@Table(name = "app_cells")
class AppCell(
    @EmbeddedId
    val id: AppCellId,
    @MapsId("serviceId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false, updatable = false)
    val service: AppService,
    @MapsId("environmentId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "environment_id", nullable = false, updatable = false)
    val environment: AppEnvironment,
    @Column(name = "app_id", nullable = false, updatable = false, length = 16)
    val appId: String = service.parentId,
    initialProductionSubdomain: String? = null,
    initialMemoryMb: Int = DEFAULT_MEMORY_MIB.toInt(),
    initialCpu: Double = DEFAULT_CPU,
    initialAlwaysOn: Boolean = false,
    initialRunInNonProduction: Boolean = false,
    initialDatabaseId: String? = null,
) {
    @Column(name = "production_subdomain", length = 63)
    final var productionSubdomain: String? = initialProductionSubdomain
        private set

    @Column(name = "memory_mb", nullable = false)
    final var memoryMb: Int = initialMemoryMb
        private set

    // DB는 0.1 단위 값을 정확히 담으려고 NUMERIC(3, 2)로 만든다. 맞추지 않으면 스키마 검증이 float(53)을 기대해 기동이 실패한다
    @Column(name = "cpu", nullable = false, columnDefinition = "numeric(3,2)")
    final var cpu: Double = initialCpu
        private set

    @Column(name = "always_on", nullable = false)
    final var alwaysOn: Boolean = initialAlwaysOn
        private set

    @Column(name = "run_in_non_production", nullable = false)
    final var runInNonProduction: Boolean = initialRunInNonProduction
        private set

    @Column(name = "database_id", length = 15)
    final var databaseId: String? = initialDatabaseId
        private set

    /** 마지막으로 빌드 없는 재시작을 요청한 시각. 러너가 없는 1차는 요청만 남긴다 (app-variable.yaml "재시작") */
    @Column(name = "restart_requested_at")
    final var restartRequestedAt: Instant? = null
        private set

    init {
        require(id == AppCellId(service.id, environment.id)) { "칸의 서비스·환경 id가 다릅니다." }
        require(service.parentId == environment.parentId && appId == service.parentId) { "서비스와 환경의 앱이 다릅니다." }
        validateSubdomain(initialProductionSubdomain)
        requireValidMemoryMb(initialMemoryMb)
        requireValidCpu(initialCpu)
    }

    fun changeProductionSubdomain(subdomain: String?) {
        validateSubdomain(subdomain)
        productionSubdomain = subdomain
    }

    fun changeMemoryMb(value: Int) {
        requireValidMemoryMb(value)
        memoryMb = value
    }

    fun changeCpu(value: Double) {
        requireValidCpu(value)
        cpu = value
    }

    /** `worker` 서비스의 production 칸은 항상 상시 실행이라 바꿀 수 없다 (app-cell.yaml 8.16) */
    fun changeAlwaysOn(value: Boolean) {
        require(service.type == AppServiceType.WEB) { "worker 서비스의 상시 실행 여부는 바꿀 수 없습니다." }
        alwaysOn = value
    }

    fun changeRunInNonProduction(value: Boolean) {
        runInNonProduction = value
    }

    fun connectDatabase(databaseId: String?) {
        this.databaseId = databaseId
    }

    fun requestRestart(at: Instant) {
        restartRequestedAt = at
    }

    private fun validateSubdomain(subdomain: String?) {
        if (environment.name == "production" && service.type == AppServiceType.WEB && service.isPublic) {
            require(subdomain != null) { "공개 웹 서비스의 production 칸에는 서브도메인이 필요합니다." }
        }
        if (subdomain == null) return
        require(environment.name == "production" && service.type == AppServiceType.WEB && service.isPublic) {
            "공개 웹 서비스의 production 칸만 서브도메인을 가질 수 있습니다."
        }
        require(SUBDOMAIN_PATTERN.matches(subdomain)) { "서브도메인 형식이 올바르지 않습니다." }
    }

    private fun requireValidMemoryMb(value: Int) {
        require(value in 512..1024) { "칸 메모리는 512~1024 MiB여야 합니다." }
    }

    private fun requireValidCpu(value: Double) {
        require(value in 0.1..1.0) { "칸 CPU는 0.1~1 vCPU여야 합니다." }
    }

    companion object {
        // 칸은 만들 때 이 값으로 시작한다 (app-service.yaml "칸(서비스 × 환경)"). 기본 CPU는 계약이 범위만 정해 서버가 고른 제안값이다
        const val DEFAULT_MEMORY_MIB = 512L
        const val DEFAULT_CPU = 0.5

        private val SUBDOMAIN_PATTERN = Regex("^[a-z](?!.*--)[a-z0-9-]{1,61}[a-z0-9]$")

        fun of(
            service: AppService,
            environment: AppEnvironment,
            productionSubdomain: String? = null,
        ) = AppCell(
            AppCellId(service.id, environment.id),
            service,
            environment,
            service.parentId,
            productionSubdomain,
            // 워커는 production 칸에서만 기본으로 상시 실행한다 (app-service.yaml "칸(서비스 × 환경)")
            initialAlwaysOn = service.type == AppServiceType.WORKER && environment.name == "production",
        )
    }
}
