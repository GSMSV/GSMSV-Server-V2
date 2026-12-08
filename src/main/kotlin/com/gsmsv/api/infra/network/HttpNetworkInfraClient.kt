package com.gsmsv.api.infra.network

import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.GoApiCaller
import com.gsmsv.api.infra.config.InfraProfiles
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

private val log = KotlinLogging.logger {}

/** 실제 Go 연동. `dev`·`local`이 아닌 프로필에서 쓴다 */
@Component
@Profile(InfraProfiles.REAL)
class HttpNetworkInfraClient(
    goRestClient: RestClient,
) : NetworkInfraClient {
    private val caller = GoApiCaller(goRestClient)

    override fun syncVmPorts(
        vmId: String,
        internalIp: String,
        ports: List<VmPortRule>,
    ): PortSyncResult {
        val result =
            caller.put(
                operation = "network.vm-ports",
                uri = "/network/vms/{vmId}/ports",
                uriVariables = mapOf("vmId" to vmId),
                body = VmPortsRequest(internalIp, ports),
                responseType = PortSyncResult::class.java,
            )
        if (!result.applied) {
            log.warn { "Go가 포트 집합을 적용하지 않았다: vmId=$vmId" }
            throw BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)
        }
        return result
    }

    override fun syncHttpsRoutes(routes: List<HttpsRoute>): RouteSyncResult {
        val result =
            caller.put(
                operation = "network.https-routes",
                uri = "/https/routes",
                uriVariables = emptyMap(),
                body = HttpsRoutesRequest(routes),
                responseType = RouteSyncResult::class.java,
            )
        if (!result.applied) {
            log.warn { "Go가 HTTPS 라우트를 적용하지 않았다" }
            throw BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)
        }
        return result
    }

    /**
     * 웹 API 5.14~5.16은 Infra 실패를 503 `UPSTREAM_UNAVAILABLE`로만 알린다 (502·409가 없다).
     * 그래서 Go가 반영하지 못한 경우(VM을 만들거나 지우는 중이라 받은 409 `INVALID_STATE`, 그 밖의 4xx·5xx, `applied: false`)도 503으로 바꾼다
     */
    override fun syncVmFirewall(
        vmId: String,
        enabled: Boolean,
        rules: List<VmFirewallRule>,
    ): FirewallSyncResult {
        val result =
            try {
                caller.put(
                    operation = "network.vm-firewall",
                    uri = "/network/vms/{vmId}/firewall",
                    uriVariables = mapOf("vmId" to vmId),
                    body = VmFirewallRequest(enabled, rules),
                    responseType = FirewallSyncResult::class.java,
                )
            } catch (e: BusinessException) {
                if (e.errorCode in FIREWALL_UPSTREAM_ERRORS) throw BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
                throw e
            }
        if (!result.applied) {
            log.warn { "Go가 VM 방화벽을 적용하지 않았다: vmId=$vmId" }
            throw BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        }
        return result
    }

    private data class VmFirewallRequest(
        @param:JsonProperty("enabled") val enabled: Boolean,
        @param:JsonProperty("rules") val rules: List<VmFirewallRule>,
    )

    private data class VmPortsRequest(
        @param:JsonProperty("internal_ip") val internalIp: String,
        @param:JsonProperty("ports") val ports: List<VmPortRule>,
    )

    private data class HttpsRoutesRequest(
        @param:JsonProperty("routes") val routes: List<HttpsRoute>,
    )

    private companion object {
        val FIREWALL_UPSTREAM_ERRORS = setOf(ErrorCode.GATEWAY_SYNC_FAILED, ErrorCode.CONFLICT)
    }
}
