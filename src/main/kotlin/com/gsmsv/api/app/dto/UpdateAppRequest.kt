package com.gsmsv.api.app.dto

import jakarta.validation.constraints.NotBlank

data class UpdateAppRequest(
    @field:NotBlank val name: String,
)
