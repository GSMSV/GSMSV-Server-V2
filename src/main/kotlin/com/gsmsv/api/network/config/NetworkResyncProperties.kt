package com.gsmsv.api.network.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 네트워크 원하는 상태 전체 재전송 설정 (내부 API 공통 규약 7장).
 *
 * [interval]은 Infra가 다시 뜨지 않았어도 전체를 다시 보내는 간격이다. `boot_id`를 보는 간격은 `check-interval`로 `@Scheduled`가 바로 읽는다.
 */
@ConfigurationProperties("gsmsv.network.resync")
data class NetworkResyncProperties(
    val interval: Duration = Duration.ofMinutes(10),
) {
    init {
        require(interval.isPositive) { "전체 재전송 간격은 0보다 커야 합니다." }
    }
}
