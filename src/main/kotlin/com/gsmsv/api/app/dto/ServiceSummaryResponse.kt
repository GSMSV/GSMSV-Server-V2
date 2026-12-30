package com.gsmsv.api.app.dto

import com.gsmsv.api.app.domain.AppService
import java.time.Instant

data class ServiceSummaryResponse(
    val id: String,
    val name: String,
    val type: String,
    val status: String,
    val source: ServiceSourceResponse,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(service: AppService) =
            ServiceSummaryResponse(
                id = service.id,
                name = service.name,
                type = service.type.value,
                status = service.status.value,
                source = ServiceSourceResponse.of(service.source),
                createdAt = service.createdAt,
                updatedAt = service.updatedAt,
            )
    }
}
