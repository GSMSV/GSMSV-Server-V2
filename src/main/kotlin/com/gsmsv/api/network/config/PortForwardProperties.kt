package com.gsmsv.api.network.config

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * 포트포워딩 설정 (Network 5.6~5.9).
 *
 * [publicHost]는 사용자가 접속할 때 쓰는 주소다. 노드를 드러내지 않는 값이어야 하고, 운영 값이라 환경 변수로 덮어쓴다.
 * **(미정)** 커스텀 외부 포트 범위([customPortMin]~[customPortMax])는 외부 포트 규칙(23번 4.12)과 함께 인프라 담당이 정한다.
 * 지금 기본값은 개발용 임시 값이고, 운영 값은 환경 변수로 덮어쓴다.
 *
 * [excludedPorts]는 기본·커스텀 포트 배정 모두에서 고르지 않는 외부 포트다. 범위 안에 게이트웨이에 손으로 만든 규칙(v1)이
 * 남아 있어, 서버 DB만 보고 고르면 겹칠 수 있다. 게이트웨이의 포트 목록 API가 생기면 이 설정 대신 그 API를 쓴다.
 */
@Validated
@ConfigurationProperties("gsmsv.network.port-forward")
data class PortForwardProperties(
    @field:NotBlank val publicHost: String,
    @field:Min(1) @field:Max(65535) val customPortMin: Int,
    @field:Min(1) @field:Max(65535) val customPortMax: Int,
    /** VM 1대의 커스텀 포트 개수 한도 */
    @field:Positive val customLimit: Int = 30,
    /** 외부 포트 배정에서 뺄 번호. 기본·커스텀 범위를 나누지 않는다 (게이트웨이에서는 같은 외부 포트 공간이다) */
    val excludedPorts: Set<Int> = emptySet(),
) {
    init {
        require(customPortMin <= customPortMax) { "커스텀 포트 범위의 시작이 끝보다 큽니다." }
        val invalid = excludedPorts.filterNot { it in PORT_RANGE }
        require(invalid.isEmpty()) { "제외할 외부 포트는 1~65535여야 합니다: $invalid" }
    }

    val customPortRange: IntRange
        get() = customPortMin..customPortMax

    private companion object {
        val PORT_RANGE = 1..65535
    }
}
