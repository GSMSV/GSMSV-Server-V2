package com.gsmsv.api.app.dto

import jakarta.validation.constraints.NotNull

data class PutVariableRequest(
    @field:NotNull
    val value: String,
    @field:NotNull
    val secret: Boolean,
) {
    // 요청을 로그에 찍어도 값이 나가지 않게 가린다
    override fun toString(): String = "PutVariableRequest(value=***, secret=$secret)"
}

data class PutVariableResponse(
    val name: String,
    val secret: Boolean,
    /** 비밀 변수는 항상 `null`이다 */
    val value: String?,
    val restarting: Boolean,
)
