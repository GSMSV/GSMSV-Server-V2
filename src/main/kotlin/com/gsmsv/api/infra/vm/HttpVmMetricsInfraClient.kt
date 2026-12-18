package com.gsmsv.api.infra.vm

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.GoApiCaller
import com.gsmsv.api.infra.config.InfraProfiles
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Instant

/** 실제 Go 연동 (Internal 13.9). `dev`·`local`이 아닌 프로필에서 쓴다 */
@Component
@Profile(InfraProfiles.REAL)
class HttpVmMetricsInfraClient(
    goRestClient: RestClient,
) : VmMetricsInfraClient {
    private val caller = GoApiCaller(goRestClient)

    override fun getMetrics(
        vmId: String,
        period: VmMetricsPeriod,
    ): List<VmMetricSample> =
        try {
            caller.getOrNull(
                operation = "vm.metrics",
                uri = "/vms/{vmId}/metrics?period={period}",
                uriVariables = mapOf("vmId" to vmId, "period" to period.name.lowercase()),
                responseType = InfraVmMetrics::class.java,
            )
        } catch (_: BusinessException) {
            // 웹 4.8은 Infra 실패를 503 하나로만 알린다. GoApiCaller가 409·502로 바꾼 것도 503으로 맞춘다
            throw BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        }?.points
            .orEmpty()
            // 계약은 Proxmox에 VM이 없으면 404를 주고, 빈 points는 Server가 만들게 정했다.
            // Go는 기록이 없을 때 nil 슬라이스를 null로 쓸 수 있어 null도 빈 목록으로 받는다
            .map { it.toSample() }
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class InfraVmMetrics(
    @param:JsonProperty("points") val points: List<InfraMetricPoint>?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class InfraMetricPoint(
    @param:JsonProperty("at") val at: Instant,
    @param:JsonProperty("cpu_percent") val cpuPercent: Double?,
    @param:JsonProperty("memory_mb") val memoryMb: Double?,
    @param:JsonProperty("net_in_bps") val netInBps: Double?,
    @param:JsonProperty("net_out_bps") val netOutBps: Double?,
    @param:JsonProperty("disk_read_bps") val diskReadBps: Double?,
    @param:JsonProperty("disk_write_bps") val diskWriteBps: Double?,
) {
    fun toSample() =
        VmMetricSample(
            at = at,
            cpuPercent = cpuPercent,
            memoryMb = memoryMb,
            netInBps = netInBps,
            netOutBps = netOutBps,
            diskReadBps = diskReadBps,
            diskWriteBps = diskWriteBps,
        )
}
