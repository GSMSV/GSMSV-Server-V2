package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.UpdateCellRequest
import com.gsmsv.api.app.dto.UpdateCellResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.service.DatabaseManageService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.global.response.FieldErrorDetail
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 8.16 칸 설정 수정 흐름 (Contracts-V2 `openapi/app-cell.yaml`). */
@Service
class AppCellCommandService(
    private val queryService: AppCellQueryService,
    private val cellRepository: AppCellRepository,
    private val advisoryLock: AdvisoryLock,
    private val quotaService: AppQuotaService,
    private val databaseManageService: DatabaseManageService,
    private val permissionsResolver: PermissionsResolver,
    private val auditRecorder: AuditRecorder,
) {
    @Transactional
    fun update(
        actor: Actor,
        app: App,
        service: AppService,
        environmentId: String,
        request: UpdateCellRequest,
    ): UpdateCellResponse {
        if (!request.hasAnyField) throw invalidField(null, "적어도 한 칸은 보내야 합니다.")
        request.memoryMb?.let { if (it !in 512..1024) throw invalidField("memory_mb", "칸 메모리는 512~1024 MiB여야 합니다.") }
        request.cpu?.let { if (it !in 0.1..1.0) throw invalidField("cpu", "칸 CPU는 0.1~1 vCPU여야 합니다.") }
        if (request.alwaysOn != null && service.type != AppServiceType.WEB) {
            throw invalidField("always_on", "worker 서비스의 상시 실행 여부는 바꿀 수 없습니다.")
        }
        val environment = queryService.loadEnvironment(app, environmentId)
        val cellId = AppCellId(service.id, environment.id)
        val cell = cellRepository.findForUpdate(cellId) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        var restartRequired = false
        val togglingAlwaysOnUp = request.alwaysOn == true && !cell.alwaysOn
        if (request.memoryMb != null || togglingAlwaysOnUp) {
            val ownerType = if (app.owner is Owner.User) AppOwnerType.USER else AppOwnerType.TEAM
            advisoryLock.lock("app:quota:${ownerType.name}:${app.owner.id}")
            val usage = quotaUsageOf(app.owner)
            request.memoryMb?.let { newValue ->
                val newTotal = usage.memoryUsedMib - cell.memoryMb + newValue
                if (newTotal > usage.memoryLimitMib) {
                    throw BusinessException(
                        ErrorCode.QUOTA_EXCEEDED,
                        details = mapOf("limit" to usage.memoryLimitMib, "used" to newTotal),
                    )
                }
            }
            if (togglingAlwaysOnUp) {
                val newAlwaysOn = usage.alwaysOnUsed + 1
                if (newAlwaysOn > usage.alwaysOnLimit) {
                    throw BusinessException(
                        ErrorCode.QUOTA_EXCEEDED,
                        details = mapOf("limit" to usage.alwaysOnLimit, "used" to newAlwaysOn),
                    )
                }
            }
        }

        request.memoryMb?.let {
            cell.changeMemoryMb(it)
            restartRequired = true
        }
        request.cpu?.let {
            cell.changeCpu(it)
            restartRequired = true
        }
        request.alwaysOn?.let { cell.changeAlwaysOn(it) }
        request.runInNonProduction?.let { cell.changeRunInNonProduction(it) }
        if (request.databaseGrn.isPresent) {
            val grn = request.databaseGrn.value
            cell.connectDatabase(grn?.let { databaseManageService.findForOwner(it, app.owner).id })
            val target = GrnParser.formatSubResource(app.owner.id, app.id, service.id)
            val action = if (grn != null) "connected" else "disconnected"
            auditRecorder.record(actor, AuditEventType.APP_CELL_DATABASE_CONNECTION_CHANGE, target, mapOf("action" to action))
            restartRequired = true
        }

        val saved = cellRepository.saveAndFlush(cell)
        val permissions = permissionsResolver.resolve(actor, app, CELL_ACTIONS)
        return UpdateCellResponse(queryService.toResponse(app, saved, permissions), restartRequired)
    }

    private fun quotaUsageOf(owner: Owner): AppQuotaUsage =
        if (owner is Owner.User) quotaService.personalUsage(owner.id) else quotaService.teamUsage(owner.id)

    private fun invalidField(
        field: String?,
        reason: String,
    ): BusinessException =
        BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail(field, reason))))

    private companion object {
        val CELL_ACTIONS = listOf(Action.VIEW, Action.UPDATE)
    }
}
