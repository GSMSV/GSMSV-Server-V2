package com.gsmsv.api.vm.dto

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank

/**
 * 개인·팀 VM 만들기 본문 (Contracts-V2 `openapi/vm.yaml` `CreateVmRequest`). 사양 칸 이름은 `_gb`지만 값은 GiB다.
 * 이름·목적의 공백 제거 뒤 길이와 운영체제별 최소 사양은 service가 검사한다.
 */
data class CreateVmRequest(
    @field:NotBlank val name: String,
    @field:NotBlank val image: String,
    @field:Min(1) val vcpu: Int,
    @field:Min(1) val ramGb: Int,
    @field:Min(1) val ssdGb: Int,
    @field:NotBlank val purpose: String,
)
