package com.gsmsv.api.app.dto

import com.fasterxml.jackson.annotation.JsonUnwrapped
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppVariable
import com.gsmsv.api.global.json.Patchable

data class VariableResponse(
    val name: String,
    val secret: Boolean,
    val value: String?,
) {
    companion object {
        /** 비밀 변수의 값은 누구에게도 다시 보여 주지 않는다 (app-cell.yaml `VariableView`) */
        fun from(variable: AppVariable) = VariableResponse(variable.name, variable.secret, if (variable.secret) null else variable.value)
    }
}

data class DatabaseRefResponse(
    val grn: String,
)

data class CellDetailResponse(
    val serviceId: String,
    val envId: String,
    val status: String,
    val url: String?,
    val subdomain: String?,
    val memoryMb: Int,
    val cpu: Double,
    val alwaysOn: Boolean,
    val runInNonProduction: Boolean,
    val database: DatabaseRefResponse?,
    val variables: List<VariableResponse>,
    val currentDeployment: String?,
    val restartCount: Int,
    val permissions: Map<String, Boolean>,
) {
    companion object {
        /** 칸 실행 상태·배포 기록은 배포 러너가 없는 1차에는 항상 같은 값이다 (app-cell.yaml) */
        fun from(
            cell: AppCell,
            url: String?,
            databaseGrn: String?,
            variables: List<AppVariable>,
            permissions: Map<String, Boolean>,
        ) = CellDetailResponse(
            serviceId = cell.service.id,
            envId = cell.environment.id,
            status = "unknown",
            url = url,
            subdomain = cell.productionSubdomain,
            memoryMb = cell.memoryMb,
            cpu = cell.cpu,
            alwaysOn = cell.alwaysOn,
            runInNonProduction = cell.runInNonProduction,
            database = databaseGrn?.let { DatabaseRefResponse(it) },
            variables = variables.map(VariableResponse::from),
            currentDeployment = null,
            restartCount = 0,
            permissions = permissions,
        )
    }
}

data class UpdateCellRequest(
    val memoryMb: Int? = null,
    val cpu: Double? = null,
    val alwaysOn: Boolean? = null,
    val databaseGrn: Patchable<String> = Patchable.absent(),
    val runInNonProduction: Boolean? = null,
) {
    val hasAnyField: Boolean
        get() = memoryMb != null || cpu != null || alwaysOn != null || databaseGrn.isPresent || runInNonProduction != null
}

data class UpdateCellResponse(
    @get:JsonUnwrapped
    val detail: CellDetailResponse,
    val restartRequired: Boolean,
)
