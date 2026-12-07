package com.gsmsv.api.network.config

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * 기본 포트(SSH·HTTP·SVC) 설정 (Network 5.9). [com.gsmsv.api.network.service.RangeDefaultPortPolicy]가 쓴다.
 *
 * **(미정)** 기본 포트의 외부 포트 규칙(23번 4.12)은 인프라 담당이 정한다. 정해질 때까지 [externalPortMin]~[externalPortMax]에서
 * 빈 번호를 고른다. 기본값은 개발용 임시 값이고, 운영 값은 환경 변수로 덮어쓴다.
 * **(미정)** 세 포트의 내부 포트도 계약에 없다. 지금은 아래 기본값으로 둔다.
 */
@Validated
@ConfigurationProperties("gsmsv.network.port-forward.defaults")
data class DefaultPortForwardProperties(
    @field:Min(1) @field:Max(65535) val externalPortMin: Int,
    @field:Min(1) @field:Max(65535) val externalPortMax: Int,
    @field:Min(1) @field:Max(65535) val sshInternalPort: Int = 22,
    @field:Min(1) @field:Max(65535) val httpInternalPort: Int = 80,
    @field:Min(1) @field:Max(65535) val svcInternalPort: Int = 8080,
) {
    init {
        require(externalPortMin <= externalPortMax) { "기본 포트 범위의 시작이 끝보다 큽니다." }
    }

    val externalPortRange: IntRange
        get() = externalPortMin..externalPortMax
}
