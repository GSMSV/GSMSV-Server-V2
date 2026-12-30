package com.gsmsv.api.app.config

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * 칸 변수 설정 (app-variable.yaml).
 *
 * [reservedNames]는 GSMSV가 칸에 주입하는 이름이다. 러너가 주입하는 이름이 정해지면 늘린다.
 * [maxCellBytes]는 칸 변수 전체의 이름+값 UTF-8 바이트 합계 한도다 (one-touch-deploy.md 6장, 32 KB).
 */
@Validated
@ConfigurationProperties("gsmsv.app.variable")
data class AppVariableProperties(
    val reservedNames: Set<String> = setOf("PORT"),
    @field:Positive val maxCellBytes: Int = 32 * 1024,
)
