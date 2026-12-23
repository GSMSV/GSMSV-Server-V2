package com.gsmsv.api.app.controller

import com.gsmsv.api.app.dto.PutVariableRequest
import com.gsmsv.api.app.dto.PutVariableResponse
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.AppVariableService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 8.17·8.18 칸 변수 넣기·바꾸기·지우기. 서비스 id는 로더로, 환경 id는 같은 앱 소속인지 서비스가 확인한다 */
@RestController
@RequestMapping("/api/v2/apps/{app_grn}/services/{service_id}/envs/{env_id}/variables/{name}")
class AppVariableController(
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val variableService: AppVariableService,
) {
    /** 8.17 변수 넣기·바꾸기. 개인 본인 / 팀 팀장·DevOps */
    @RequirePermission(Action.UPDATE)
    @PutMapping
    fun put(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @PathVariable("env_id") environmentId: String,
        @PathVariable("name") name: String,
        @Valid @RequestBody request: PutVariableRequest,
    ): PutVariableResponse {
        val actor = user.toActor()
        val loaded = subResourceLoader.load(actor, grn.value, serviceId, Action.UPDATE, appReader, serviceReader)
        return variableService.put(actor, loaded.parent, loaded.child, environmentId, name, request)
    }

    /** 8.18 변수 지우기. 개인 본인 / 팀 팀장·DevOps */
    @RequirePermission(Action.UPDATE)
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable("app_grn") grn: Grn,
        @PathVariable("service_id") serviceId: String,
        @PathVariable("env_id") environmentId: String,
        @PathVariable("name") name: String,
    ) {
        val actor = user.toActor()
        val loaded = subResourceLoader.load(actor, grn.value, serviceId, Action.UPDATE, appReader, serviceReader)
        variableService.delete(actor, loaded.parent, loaded.child, environmentId, name)
    }
}
