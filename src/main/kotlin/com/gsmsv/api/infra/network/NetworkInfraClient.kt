package com.gsmsv.api.infra.network

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue

/**
 * Go 네트워크 내부 API 클라이언트 (Internal 13.6 포트 집합, 13.7 HTTPS 라우트, VM 방화벽). 모두 선언형이다.
 *
 * 부르는 쪽이 DB 값으로 원하는 상태 전체를 만들어 넘기고, 클라이언트는 그대로 보낸다. 차이 계산과 잔존 룰 정리는 Go가 한다.
 * 권한 판단은 하지 않는다. 호출은 로더를 통과한 service에서만 한다.
 * 실패는 [com.gsmsv.api.global.exception.BusinessException]으로 던진다
 * (`GATEWAY_SYNC_FAILED` 502, `UPSTREAM_UNAVAILABLE` 503).
 */
interface NetworkInfraClient {
    /** VM의 포트 집합 전체를 맞춘다. [ports]가 비어 있으면 전부 회수한다 (VM 삭제 때) */
    fun syncVmPorts(
        vmId: String,
        internalIp: String,
        ports: List<VmPortRule>,
    ): PortSyncResult

    /** 활성 도메인 전체 목록으로 HTTPS 라우트를 맞춘다 */
    fun syncHttpsRoutes(routes: List<HttpsRoute>): RouteSyncResult

    /**
     * VM 방화벽의 원하는 상태 전체(켜짐 여부와 규칙 목록)를 맞춘다 (`syncVmFirewall`). [rules]의 순서가 검사 순서다.
     * 목적지는 보내지 않는다. VM 단위 규칙이라 목적지는 늘 그 VM이다
     */
    fun syncVmFirewall(
        vmId: String,
        enabled: Boolean,
        rules: List<VmFirewallRule>,
    ): FirewallSyncResult
}

enum class PortProtocol(
    @get:JsonValue val wire: String,
) {
    TCP("tcp"),
    UDP("udp"),
}

data class VmPortRule(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("external") val external: Int,
    @param:JsonProperty("internal") val internal: Int,
    @param:JsonProperty("protocol") val protocol: PortProtocol,
    /** IP 또는 CIDR. 없으면 모두 허용 */
    @param:JsonProperty("allowed_source") val allowedSource: String? = null,
)

/** 값은 모두 웹 API와 같은 소문자다 (`accept`, `in`, `tcp`). 가상화 서버 값으로 바꾸는 일은 Go가 한다 */
data class VmFirewallRule(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("action") val action: String,
    @param:JsonProperty("direction") val direction: String,
    @param:JsonProperty("protocol") val protocol: String,
    /** 단일 포트 또는 `시작:끝`. null이면 모든 포트. `icmp`에는 싣지 않는다 */
    @param:JsonProperty("dport") val dport: String? = null,
    /** 상대편 IP 또는 CIDR. null이면 모든 주소 */
    @param:JsonProperty("source") val source: String? = null,
)

/**
 * HTTPS 라우트 한 개. 계약의 `oneOf`대로 보낼 곳은 [upstream](VM)과 [service](원터치 배포 칸) 가운데 하나만 갖는다.
 * 비어 있는 쪽은 JSON에 싣지 않는다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class HttpsRoute(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("host") val host: String,
    /** VM으로 보낼 곳. `{내부 IP}:{포트}` */
    @param:JsonProperty("upstream") val upstream: String? = null,
    @param:JsonProperty("service") val service: HttpsRouteService? = null,
) {
    init {
        // 둘 다 있거나 둘 다 없으면 Go가 어느 쪽으로 보낼지 정할 수 없다
        require((upstream == null) != (service == null)) { "HTTPS 라우트는 upstream과 service 가운데 하나만 가져야 한다" }
    }

    companion object {
        fun toVm(
            id: String,
            host: String,
            upstream: String,
        ): HttpsRoute = HttpsRoute(id = id, host = host, upstream = upstream)

        fun toService(
            id: String,
            host: String,
            service: HttpsRouteService,
        ): HttpsRoute = HttpsRoute(id = id, host = host, service = service)
    }
}

/** 원터치 배포의 칸(앱·환경·서비스) */
data class HttpsRouteService(
    @param:JsonProperty("app_id") val appId: String,
    @param:JsonProperty("env_id") val envId: String,
    @param:JsonProperty("service_id") val serviceId: String,
)

// added·removed의 형식(개수/목록)은 명세에 없다. 개수로 받고, Go 명세가 정해지면 맞춘다
@JsonIgnoreProperties(ignoreUnknown = true)
data class PortSyncResult(
    @param:JsonProperty("applied") val applied: Boolean,
    @param:JsonProperty("added") val added: Int = 0,
    @param:JsonProperty("removed") val removed: Int = 0,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class FirewallSyncResult(
    @param:JsonProperty("applied") val applied: Boolean,
    @param:JsonProperty("added") val added: Int = 0,
    @param:JsonProperty("removed") val removed: Int = 0,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class RouteSyncResult(
    @param:JsonProperty("applied") val applied: Boolean,
)
