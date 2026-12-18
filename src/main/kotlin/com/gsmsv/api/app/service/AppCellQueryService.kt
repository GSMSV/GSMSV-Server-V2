package com.gsmsv.api.app.service

import com.gsmsv.api.app.config.AppSubdomainProperties
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.CellDetailResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppVariableRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.SubResourceType
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 8.15 칸 상세 조회 흐름 (Contracts-V2 `openapi/app-cell.yaml`).
 *
 * 칸은 (서비스 id, 환경 id)로 가리킨다. `SubResourceLoader`는 한 단계만 받아 서비스까지만 확인하므로,
 * 환경 id는 이 서비스가 직접 형식을 검사하고 같은 앱 소속인지 확인한다 (한 단계 하위 자원 규칙, 23번).
 */
@Service
class AppCellQueryService(
    private val environmentRepository: AppEnvironmentRepository,
    private val cellRepository: AppCellRepository,
    private val variableRepository: AppVariableRepository,
    private val permissionsResolver: PermissionsResolver,
    private val subdomainProperties: AppSubdomainProperties,
) {
    @Transactional(readOnly = true)
    fun get(
        actor: Actor,
        app: App,
        service: AppService,
        environmentId: String,
    ): CellDetailResponse {
        val environment = loadEnvironment(app, environmentId)
        val cell = loadCell(service, environment)
        val permissions = permissionsResolver.resolve(actor, app, CELL_ACTIONS)
        return toResponse(app, cell, permissions)
    }

    /** 환경 id 형식을 검사하고, 그 환경이 이 앱의 것인지 확인한다. @throws BusinessException 형식 오류는 400, 다른 앱의 환경이면 404 */
    fun loadEnvironment(
        app: App,
        environmentId: String,
    ): AppEnvironment {
        IdParser.parseSubResourceId(environmentId, SubResourceType.ENVIRONMENT)
        val environment =
            environmentRepository.findById(environmentId).orElse(null) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (environment.parentId != app.id) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        return environment
    }

    fun loadCell(
        service: AppService,
        environment: AppEnvironment,
    ): AppCell =
        cellRepository.findById(AppCellId(service.id, environment.id)).orElse(null)
            ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

    fun toResponse(
        app: App,
        cell: AppCell,
        permissions: Map<String, Boolean>,
    ): CellDetailResponse {
        val databaseGrn = cell.databaseId?.let { GrnParser.format(app.owner.id, it) }
        val variables = variableRepository.findAllByCell(cell.id.serviceId, cell.id.environmentId)
        return CellDetailResponse.from(cell, urlOf(cell), databaseGrn, variables, permissions)
    }

    /** 비공개 서비스나 worker는 공개 주소가 없다. production은 서브도메인, 그 밖은 자동 생성 주소다 (one-touch-deploy.md 5장) */
    private fun urlOf(cell: AppCell): String? {
        if (cell.service.type != AppServiceType.WEB || !cell.service.isPublic) return null
        val host =
            if (cell.environment.name == "production") {
                cell.productionSubdomain ?: return null
            } else {
                "${cell.service.id.substringAfter('-')}--${cell.environment.id.substringAfter('-')}"
            }
        return "https://$host.${subdomainProperties.baseDomain}"
    }

    private companion object {
        val CELL_ACTIONS = listOf(Action.VIEW, Action.UPDATE)
    }
}
