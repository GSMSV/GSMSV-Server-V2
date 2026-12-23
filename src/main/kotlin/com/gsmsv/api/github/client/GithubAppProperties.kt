package com.gsmsv.api.github.client

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/**
 * GitHub 앱 연동 설정. 모두 비밀값이거나 앱별 고정값이라 환경 변수로만 받는다.
 *
 * [privateKey]는 PKCS#8 PEM이어야 한다(`-----BEGIN PRIVATE KEY-----`). GitHub가 주는 키는 보통 PKCS#1이라
 * `openssl pkcs8 -topk8 -nocrypt -in github-app.pem -out github-app-pkcs8.pem`으로 한 번 바꿔서 넣는다.
 */
@Validated
@ConfigurationProperties("gsmsv.github")
data class GithubAppProperties(
    @field:NotBlank val appId: String,
    @field:NotBlank val appSlug: String,
    @field:NotBlank val privateKey: String,
    @field:NotBlank val oauthClientId: String,
    @field:NotBlank val oauthClientSecret: String,
    val connectTimeout: Duration = Duration.ofSeconds(3),
    val readTimeout: Duration = Duration.ofSeconds(5),
) {
    // 시크릿이 로그나 예외 메시지에 찍히지 않게 한다
    override fun toString(): String = "GithubAppProperties(appId=$appId, appSlug=$appSlug)"
}
