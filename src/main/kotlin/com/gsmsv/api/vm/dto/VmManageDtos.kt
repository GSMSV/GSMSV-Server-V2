package com.gsmsv.api.vm.dto

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import java.time.Instant

/**
 * VM 이름·사용 목적 수정 본문 (Contracts-V2 `openapi/vm.yaml` `UpdateVmRequest`). 보낸 칸만 바꾼다.
 * 둘 다 없는지와 공백 제거 뒤 길이는 service가 검사한다.
 */
data class UpdateVmRequest(
    val name: String? = null,
    val purpose: String? = null,
)

data class UpdateVmResponse(
    val grn: String,
    val name: String,
    val purpose: String?,
)

/** 전원 제어 본문 (`PowerVmRequest`) */
data class PowerVmRequest(
    @field:NotBlank
    @field:Pattern(regexp = "start|stop|shutdown|reboot", message = "start, stop, shutdown, reboot 중 하나여야 합니다.")
    val action: String,
)

data class ExtendVmResponse(
    val expiresAt: Instant,
    val previousExpiresAt: Instant,
)

/**
 * 사양 변경 본문 (`ResizeVmRequest`). 보낸 값만 바꾸고, 값은 바꾼 뒤의 전체 사양이다. 칸 이름은 `_gb`지만 값은 GiB다.
 * 아무 값도 없거나 모두 지금과 같은지는 service가 검사한다.
 */
data class ResizeVmRequest(
    @field:Min(1) val vcpu: Int? = null,
    @field:Min(1) val ramGb: Int? = null,
    @field:Min(1) val ssdGb: Int? = null,
)
