package com.gsmsv.api.network.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

// 하이픈으로 시작하거나 끝나는 호스트는 Infra가 거절하므로 여기서 400으로 막는다 (계약 network.yaml Subdomain)
private const val SUBDOMAIN_PATTERN = "^[a-z0-9]([a-z0-9-]*[a-z0-9])?$"
private const val SUBDOMAIN_MESSAGE = "영문 소문자·숫자·하이픈(-)만 쓸 수 있고, 하이픈으로 시작하거나 끝날 수 없습니다."

/** 5.11 요청. 빠진 칸도 400 `VALIDATION_FAILED`로 알리려고 nullable로 받고 Bean Validation으로 막는다 */
data class CreateDomainRequest(
    @field:NotNull
    @field:Size(min = 1, max = 63)
    @field:Pattern(regexp = SUBDOMAIN_PATTERN, message = SUBDOMAIN_MESSAGE)
    val subdomain: String?,
    @field:NotNull
    @field:Min(1)
    @field:Max(65535)
    val internalPort: Int?,
)

/** 5.12 요청. 두 칸 모두 선택이고, 보낸 칸만 바꾼다. 둘 다 없거나 `null`이면 400이다. 규칙은 5.11과 같다 */
data class UpdateDomainRequest(
    @field:Size(min = 1, max = 63)
    @field:Pattern(regexp = SUBDOMAIN_PATTERN, message = SUBDOMAIN_MESSAGE)
    val subdomain: String? = null,
    @field:Min(1)
    @field:Max(65535)
    val internalPort: Int? = null,
)

/** 5.12 응답 */
data class UpdateDomainResponse(
    val id: String,
    val url: String,
    val internalPort: Int,
    val syncStatus: String,
)

data class DomainResponse(
    val id: String,
    val subdomain: String,
    val url: String,
    val internalPort: Int,
    val syncStatus: String,
)

data class DomainLimits(
    val perVm: Int,
)

/** 5.10 응답 */
data class DomainListResponse(
    val items: List<DomainResponse>,
    val limits: DomainLimits,
)

/** 5.11 응답 */
data class CreateDomainResponse(
    val id: String,
    val url: String,
    val syncStatus: String,
)
