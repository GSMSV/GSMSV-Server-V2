package com.gsmsv.api.app.config

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/** [baseDomain]은 production 서브도메인·비production 자동 주소 뒤에 붙는 기본 도메인이다. 운영 값이라 환경 변수로 덮어쓴다 */
@Validated
@ConfigurationProperties("gsmsv.app.subdomain")
data class AppSubdomainProperties(
    val reserved: Set<String> = emptySet(),
    @field:NotBlank val baseDomain: String = "localhost",
)
