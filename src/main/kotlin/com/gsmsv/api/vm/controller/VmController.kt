package com.gsmsv.api.vm.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Authenticated
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.vm.domain.VmPowerAction
import com.gsmsv.api.vm.dto.CreatedVmResource
import com.gsmsv.api.vm.dto.ExtendVmResponse
import com.gsmsv.api.vm.dto.PowerVmRequest
import com.gsmsv.api.vm.dto.ResizeVmRequest
import com.gsmsv.api.vm.dto.UpdateVmRequest
import com.gsmsv.api.vm.dto.UpdateVmResponse
import com.gsmsv.api.vm.dto.VmDetailResponse
import com.gsmsv.api.vm.dto.VmMetricsResponse
import com.gsmsv.api.vm.dto.VmSummaryResponse
import com.gsmsv.api.vm.service.VmDeletionService
import com.gsmsv.api.vm.service.VmManageService
import com.gsmsv.api.vm.service.VmMetricsService
import com.gsmsv.api.vm.service.VmPowerService
import com.gsmsv.api.vm.service.VmQueryService
import com.gsmsv.api.vm.service.VmResizeService
import com.gsmsv.api.vm.service.VmResourceReader
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/vms")
class VmController(
    private val loader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val vmQueryService: VmQueryService,
    private val vmMetricsService: VmMetricsService,
    private val vmManageService: VmManageService,
    private val vmPowerService: VmPowerService,
    private val vmResizeService: VmResizeService,
    private val vmDeletionService: VmDeletionService,
) {
    /** 4.5 VM 목록. `owner`는 `me` 또는 `team-…`이다. 볼 수 없는 팀이면 빈 목록이 아니라 404다 */
    @Authenticated
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @RequestParam(required = false) owner: String?,
        @Valid @ModelAttribute page: CursorPageRequest,
    ): CursorPage<VmSummaryResponse> = vmQueryService.list(user.toActor(), parseOwner(user, owner), page)

    /** 4.6 VM 상세. 본인·팀원 전원·관리자 */
    @RequirePermission(Action.VIEW)
    @GetMapping("/{grn}")
    fun get(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
    ): VmDetailResponse {
        val actor = user.toActor()
        val vm = loader.load(actor, grn.value, Action.VIEW, vmReader)
        return vmQueryService.get(actor, vm)
    }

    /** 4.8 VM 사용량 그래프. 본인·팀원 전원·관리자. `period`는 `hour`(기본) 또는 `day`다 */
    @RequirePermission(Action.VIEW)
    @GetMapping("/{grn}/metrics")
    fun metrics(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @RequestParam(required = false) period: String?,
    ): VmMetricsResponse {
        val vm = loader.load(user.toActor(), grn.value, Action.VIEW, vmReader)
        return vmMetricsService.get(vm, period)
    }

    /** 4.9 이름·사용 목적 수정. 개인 본인, 팀 팀장·DevOps, 관리자 */
    @RequirePermission(Action.UPDATE)
    @PatchMapping("/{grn}")
    fun update(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @Valid @RequestBody request: UpdateVmRequest,
    ): UpdateVmResponse {
        val vm = loader.load(user.toActor(), grn.value, Action.UPDATE, vmReader)
        return vmManageService.update(vm, request)
    }

    /** 4.13 삭제. 확인 헤더는 로더를 통과한 뒤 service가 본다 */
    @RequirePermission(Action.DELETE)
    @Idempotent
    @DeleteMapping("/{grn}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun delete(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @RequestHeader(ConfirmationHeaders.NAME_HEADER, required = false) confirmName: String?,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val actor = user.toActor()
        val vm = loader.load(actor, grn.value, Action.DELETE, vmReader)
        return vmDeletionService.beginDeletion(actor, vm, confirmName)
    }

    /** 4.10 전원 제어. 개인 본인, 팀 팀장·DevOps, 관리자 */
    @RequirePermission(Action.POWER)
    @PostMapping("/{grn}/power")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun power(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @Valid @RequestBody request: PowerVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val actor = user.toActor()
        val vm = loader.load(actor, grn.value, Action.POWER, vmReader)
        // 값은 Bean Validation이 이미 네 가지로 좁혔다
        val action = checkNotNull(VmPowerAction.fromValue(request.action)) { "검증을 지난 전원 동작입니다: ${request.action}" }
        return vmPowerService.power(actor, vm, action)
    }

    /** 4.11 사용 기간 연장. 개인 본인, 팀 팀원 전원, 관리자 */
    @RequirePermission(Action.EXTEND)
    @PostMapping("/{grn}/extend")
    fun extend(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
    ): ExtendVmResponse {
        val vm = loader.load(user.toActor(), grn.value, Action.EXTEND, vmReader)
        return vmManageService.extend(vm)
    }

    /** 4.12 사양 변경. 개인 본인, 팀 팀장·DevOps, 관리자 */
    @RequirePermission(Action.RESIZE)
    @PatchMapping("/{grn}/spec")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun resize(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @Valid @RequestBody request: ResizeVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val actor = user.toActor()
        val vm = loader.load(actor, grn.value, Action.RESIZE, vmReader)
        return vmResizeService.resize(actor, vm, request)
    }

    private fun parseOwner(
        user: AuthenticatedUser,
        owner: String?,
    ): Owner? =
        when (owner) {
            null -> null
            "me" -> Owner.User(user.userId)
            else -> Owner.Team(IdParser.requireTeamId(owner))
        }
}
