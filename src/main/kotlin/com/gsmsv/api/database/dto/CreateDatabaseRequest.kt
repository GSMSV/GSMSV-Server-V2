package com.gsmsv.api.database.dto

import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern

/**
 * `name` 규칙(앞뒤 공백을 지운 뒤 1~30자, 제어 문자 금지)은 이름 수정(7.7)과 같아서 service가 `Database.isValidName`으로 검사한다.
 * `engine`은 1차에서 `mysql`만 받는다. `postgresql`은 두 번째 단계라 400 `VALIDATION_FAILED`다 (24번 DBaaS).
 */
data class CreateDatabaseRequest(
    @field:NotNull
    val name: String,
    @field:NotNull
    @field:Pattern(regexp = "mysql", message = "지금은 mysql만 만들 수 있습니다.")
    val engine: String,
)
