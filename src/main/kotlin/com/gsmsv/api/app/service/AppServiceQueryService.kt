package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.dto.ServiceDetailResponse
import com.gsmsv.api.app.dto.ServiceSummaryResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AppServiceQueryService(
    private val serviceRepository: AppServiceRepository,
    private val cellRepository: AppCellRepository,
    private val permissionsResolver: PermissionsResolver,
) {
    /** 8.40 서비스 목록. 만든 순서(생성 오래된 순)로 커서 페이지를 나눈다. */
    @Transactional(readOnly = true)
    fun list(
        app: App,
        page: CursorPageRequest,
    ): CursorPage<ServiceSummaryResponse> {
        val cursor = page.decodedCursor()
        val rows =
            serviceRepository
                .findAllByAppId(app.id)
                .sortedWith(compareBy<AppService> { it.createdAt }.thenBy { it.id })
                .filter { cursor == null || it.createdAt > cursor.createdAt || (it.createdAt == cursor.createdAt && it.id > cursor.id) }
                .take(page.limit + 1)
        return CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }, ServiceSummaryResponse::from)
    }

    /** 8.41 서비스 상세. production 칸의 서브도메인을 더해 돌려준다. */
    @Transactional(readOnly = true)
    fun get(
        actor: Actor,
        app: App,
        service: AppService,
    ): ServiceDetailResponse {
        val subdomain = cellRepository.findByServiceIdAndEnvironmentName(service.id, "production")?.productionSubdomain
        val permissions = permissionsResolver.resolve(actor, app, SERVICE_ACTIONS)
        return ServiceDetailResponse.from(service, subdomain, permissions)
    }

    private companion object {
        val SERVICE_ACTIONS = listOf(Action.VIEW, Action.UPDATE, Action.DELETE)
    }
}
