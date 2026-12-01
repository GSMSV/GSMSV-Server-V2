package com.gsmsv.api.app.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.app.domain.AppService
import java.time.Instant

data class ServiceDetailResponse(
    val id: String,
    val name: String,
    val type: String,
    val status: String,
    val source: ServiceSourceResponse,
    val startCommand: String?,
    @get:JsonProperty("public")
    val isPublic: Boolean,
    val subdomain: String?,
    val healthcheckPath: String?,
    val preDeployCommand: String?,
    val preDeployTimeoutSec: Int,
    val createdAt: Instant,
    val updatedAt: Instant,
    val permissions: Map<String, Boolean>,
) {
    companion object {
        fun from(
            service: AppService,
            subdomain: String?,
            permissions: Map<String, Boolean>,
        ) = ServiceDetailResponse(
            id = service.id,
            name = service.name,
            type = service.type.value,
            status = service.status.value,
            source = ServiceSourceResponse.of(service.source),
            startCommand = service.startCommand,
            isPublic = service.isPublic,
            subdomain = subdomain,
            healthcheckPath = service.healthcheckPath,
            preDeployCommand = service.preDeployCommand,
            preDeployTimeoutSec = service.preDeployTimeoutSec,
            createdAt = service.createdAt,
            updatedAt = service.updatedAt,
            permissions = permissions,
        )
    }
}
