package com.gsmsv.api.app.dto

import com.gsmsv.api.app.domain.AppEnvironment
import java.time.Instant

data class EnvironmentSummaryResponse(
    val id: String,
    val name: String,
    val kind: String,
    val branch: String?,
    val autoDeploy: Boolean,
    val waitForCi: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(environment: AppEnvironment) =
            EnvironmentSummaryResponse(
                id = environment.id,
                name = environment.name,
                kind = environment.kind.value,
                branch = environment.branch,
                autoDeploy = environment.autoDeploy,
                waitForCi = environment.waitForCi,
                createdAt = environment.createdAt,
                updatedAt = environment.updatedAt,
            )
    }
}

data class EnvironmentCellResponse(
    val serviceId: String,
    val memoryMb: Int,
    val alwaysOn: Boolean,
)

data class UpdateEnvironmentRequest(
    val branch: String? = null,
    val autoDeploy: Boolean? = null,
    val waitForCi: Boolean? = null,
) {
    val hasAnyField: Boolean
        get() = branch != null || autoDeploy != null || waitForCi != null
}

data class EnvironmentDetailResponse(
    val id: String,
    val name: String,
    val kind: String,
    val branch: String?,
    val autoDeploy: Boolean,
    val waitForCi: Boolean,
    val cells: List<EnvironmentCellResponse>,
    val createdAt: Instant,
    val updatedAt: Instant,
    val permissions: Map<String, Boolean>,
) {
    companion object {
        fun from(
            environment: AppEnvironment,
            cells: List<EnvironmentCellResponse>,
            permissions: Map<String, Boolean>,
        ) = EnvironmentDetailResponse(
            id = environment.id,
            name = environment.name,
            kind = environment.kind.value,
            branch = environment.branch,
            autoDeploy = environment.autoDeploy,
            waitForCi = environment.waitForCi,
            cells = cells,
            createdAt = environment.createdAt,
            updatedAt = environment.updatedAt,
            permissions = permissions,
        )
    }
}
