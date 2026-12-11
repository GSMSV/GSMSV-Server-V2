package com.gsmsv.api.network.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.network.dto.CreateDomainRequest
import com.gsmsv.api.network.dto.CreateDomainResponse
import com.gsmsv.api.network.dto.DomainListResponse
import com.gsmsv.api.network.dto.UpdateDomainRequest
import com.gsmsv.api.network.dto.UpdateDomainResponse
import com.gsmsv.api.network.service.DomainResourceReader
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.vm.service.VmResourceReader
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/vms/{grn}/domains")
class DomainController(
    private val loader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val vmReader: VmResourceReader,
    private val domainReader: DomainResourceReader,
    private val domainService: DomainService,
) {
    /** 5.10 HTTPS 도메인 목록. 본인·팀원 전원·관리자 */
    @RequirePermission(Action.VIEW)
    @GetMapping
    fun list(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
    ): DomainListResponse {
        val vm = loader.load(user.toActor(), grn.value, Action.VIEW, vmReader)
        return domainService.list(vm)
    }

    /** 5.11 HTTPS 도메인 연결. 개인 본인 / 팀 팀장·DevOps */
    @RequirePermission(Action.DOMAIN)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @Valid @RequestBody request: CreateDomainRequest,
    ): CreateDomainResponse {
        val vm = loader.load(user.toActor(), grn.value, Action.DOMAIN, vmReader)
        // @Valid가 null을 막았다
        return domainService.create(vm, checkNotNull(request.subdomain), checkNotNull(request.internalPort))
    }

    /**
     * 5.12 HTTPS 도메인 수정. 개인 본인 / 팀 팀장·DevOps.
     * 다른 VM의 도메인 id면 로더가 404를 낸다 (부모가 요청 VM과 달라도 존재를 드러내지 않는다)
     */
    @RequirePermission(Action.DOMAIN)
    @PatchMapping("/{domainId}")
    fun update(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @PathVariable domainId: String,
        @Valid @RequestBody request: UpdateDomainRequest,
    ): UpdateDomainResponse {
        val loaded = subResourceLoader.load(user.toActor(), grn.value, domainId, Action.DOMAIN, vmReader, domainReader)
        return domainService.update(loaded.child, request.subdomain, request.internalPort)
    }

    /** 5.13 HTTPS 도메인 삭제. 개인 본인 / 팀 팀장·DevOps. 없거나 다른 VM의 도메인이면 404 */
    @RequirePermission(Action.DOMAIN)
    @DeleteMapping("/{domainId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @PathVariable domainId: String,
    ) {
        val loaded = subResourceLoader.load(user.toActor(), grn.value, domainId, Action.DOMAIN, vmReader, domainReader)
        domainService.delete(loaded.child)
    }
}
