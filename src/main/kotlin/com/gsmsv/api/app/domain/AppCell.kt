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
) {
    @Column(name = "production_subdomain", length = 63)
    final var productionSubdomain: String? = initialProductionSubdomain
        private set

    init {
        require(id == AppCellId(service.id, environment.id)) { "칸의 서비스·환경 id가 다릅니다." }
        require(service.parentId == environment.parentId && appId == service.parentId) { "서비스와 환경의 앱이 다릅니다." }
        validateSubdomain(initialProductionSubdomain)
    }

    fun changeProductionSubdomain(subdomain: String?) {
        validateSubdomain(subdomain)
        productionSubdomain = subdomain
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

    companion object {
        // 칸은 아직 칸마다 다른 메모리를 저장하지 않는다. 새 칸은 모두 이 값이다 (app-service.yaml "칸(서비스 × 환경)")
        const val DEFAULT_MEMORY_MIB = 512L

        private val SUBDOMAIN_PATTERN = Regex("^[a-z](?!.*--)[a-z0-9-]{1,61}[a-z0-9]$")

        fun of(
            service: AppService,
            environment: AppEnvironment,
            productionSubdomain: String? = null,
        ) = AppCell(AppCellId(service.id, environment.id), service, environment, service.parentId, productionSubdomain)
    }
}
