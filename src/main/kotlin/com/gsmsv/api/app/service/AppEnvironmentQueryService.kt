package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.EnvironmentCellResponse
import com.gsmsv.api.app.dto.EnvironmentDetailResponse
import com.gsmsv.api.app.dto.EnvironmentSummaryResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 8.42·8.43 환경 조회 흐름 (Contracts-V2 `openapi/app-environment.yaml`). */
@Service
class AppEnvironmentQueryService(
    private val environmentRepository: AppEnvironmentRepository,
    private val cellRepository: AppCellRepository,
    private val permissionsResolver: PermissionsResolver,
) {
    /** 8.42 환경 목록. 만든 순서(생성 오래된 순)로 커서 페이지를 나눈다. */
    @Transactional(readOnly = true)
    fun list(
        app: App,
        page: CursorPageRequest,
    ): CursorPage<EnvironmentSummaryResponse> {
        val cursor = page.decodedCursor()
        val rows =
            environmentRepository
                .findAllByAppId(app.id)
                .sortedWith(compareBy<AppEnvironment> { it.createdAt }.thenBy { it.id })
                .filter { cursor == null || it.createdAt > cursor.createdAt || (it.createdAt == cursor.createdAt && it.id > cursor.id) }
                .take(page.limit + 1)
        return CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }, EnvironmentSummaryResponse::from)
    }

    /** 8.43 환경 상세. 칸은 서비스를 만든 순서로 나열한다. */
    @Transactional(readOnly = true)
    fun get(
        actor: Actor,
        app: App,
        environment: AppEnvironment,
    ): EnvironmentDetailResponse {
        val cells =
            cellRepository
                .findAllByEnvironmentId(environment.id)
                .sortedBy { it.service.createdAt }
                .map {
                    EnvironmentCellResponse(
                        it.service.id,
                        AppCell.DEFAULT_MEMORY_MIB.toInt(),
                        it.service.type == AppServiceType.WORKER,
                    )
                }
        val permissions = permissionsResolver.resolve(actor, app, ENVIRONMENT_ACTIONS).toMutableMap()
        if (!environment.canDelete) permissions[Action.DELETE.permissionKey] = false
        return EnvironmentDetailResponse.from(environment, cells, permissions)
    }

    private companion object {
        val ENVIRONMENT_ACTIONS = listOf(Action.VIEW, Action.UPDATE, Action.DELETE)
    }
}
