package com.gsmsv.api.network.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/** 5.7 요청. 빠진 칸도 400 `VALIDATION_FAILED`로 알리려고 nullable로 받고 Bean Validation으로 막는다 */
data class CreatePortForwardRequest(
    @field:NotNull
    @field:Min(1)
    @field:Max(65535)
    val internalPort: Int?,
    @field:NotNull
    @field:Pattern(regexp = "^(tcp|udp)$", message = "tcp 또는 udp만 쓸 수 있습니다.")
    val protocol: String?,
    @field:IpOrCidr
    val allowedSource: String?,
    // 명세에 길이 제한이 없어 DB 칸 길이로 막는다
    @field:Size(max = 200)
    val description: String?,
)

data class PortForwardResponse(
    val id: String,
    val kind: String,
    val externalPort: Int,
    val internalPort: Int,
    val protocol: String,
    val allowedSource: String?,
    val description: String?,
)

data class PortForwardLimits(
    val custom: Int,
)

/** 5.6 응답 */
data class PortForwardListResponse(
    val items: List<PortForwardResponse>,
    val publicHost: String,
    val limits: PortForwardLimits,
)

/** 5.7 응답 */
data class CreatePortForwardResponse(
    val id: String,
    val externalPort: Int,
    val internalPort: Int,
    val protocol: String,
    val syncStatus: String,
)

/** 5.9 응답. [restored]는 다시 만든 기본 포트 개수다 (빠진 게 없으면 0) */
data class RestoreDefaultsResponse(
    val restored: Int,
    val items: List<RestoredPortForward>,
)

data class RestoredPortForward(
    val id: String,
    val kind: String,
    val externalPort: Int,
)
