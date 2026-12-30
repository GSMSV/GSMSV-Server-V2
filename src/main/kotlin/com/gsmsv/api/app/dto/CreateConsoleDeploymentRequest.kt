package com.gsmsv.api.app.dto

import jakarta.validation.constraints.Pattern

/** 8.19 콘솔에서 배포 요청. 계약 `CreateConsoleDeploymentRequest` */
data class CreateConsoleDeploymentRequest(
    @field:Pattern(regexp = "^[0-9a-f]{40}$", message = "커밋 SHA 40자(소문자)여야 합니다.")
    val commit: String? = null,
)
