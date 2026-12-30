package com.gsmsv.api.infra.app

import com.gsmsv.api.infra.GoApiCaller
import com.gsmsv.api.infra.build.InfraLogPage
import com.gsmsv.api.infra.build.LogQuery
import com.gsmsv.api.infra.config.InfraProfiles
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.VmMetricSample
import com.gsmsv.api.infra.vm.VmMetricsPeriod
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/** 실제 Go 연동. `dev`·`local`이 아닌 프로필에서 쓴다 */
@Component
@Profile(InfraProfiles.REAL)
class HttpAppRuntimeInfraClient(
    goRestClient: RestClient,
) : AppRuntimeInfraClient {
    private val caller = GoApiCaller(goRestClient)

    override fun deployService(
        service: InfraServiceRef,
        request: InfraServiceDeployRequest,
        idempotencyKey: String,
    ): InfraJobAccepted =
        caller.put(
            operation = "service.deploy",
            uri = SERVICE_URI,
            uriVariables = service.variables(),
            headers = mapOf(IDEMPOTENCY_KEY to idempotencyKey),
            body = request,
            responseType = InfraJobAccepted::class.java,
        )

    override fun getService(service: InfraServiceRef): InfraServiceState? =
        caller.getOrNull(
            operation = "service.get",
            uri = SERVICE_URI,
            uriVariables = service.variables(),
            responseType = InfraServiceState::class.java,
        )

    override fun restartService(
        service: InfraServiceRef,
        idempotencyKey: String,
    ): InfraJobAccepted? =
        caller.postOrNull(
            operation = "service.restart",
            uri = "$SERVICE_URI/restart",
            uriVariables = service.variables(),
            headers = mapOf(IDEMPOTENCY_KEY to idempotencyKey),
            body = null,
            responseType = InfraJobAccepted::class.java,
        )

    override fun deleteService(
        service: InfraServiceRef,
        idempotencyKey: String,
    ): InfraJobAccepted =
        caller.delete(
            operation = "service.delete",
            uri = SERVICE_URI,
            uriVariables = service.variables(),
            headers = mapOf(IDEMPOTENCY_KEY to idempotencyKey),
            responseType = InfraJobAccepted::class.java,
        )

    override fun getServiceLogs(
        service: InfraServiceRef,
        cursor: String?,
        limit: Int?,
    ): InfraLogPage? {
        val query = LogQuery(cursor, limit)
        return caller.getOrNull(
            operation = "service.logs",
            uri = "$SERVICE_URI/logs" + query.template,
            uriVariables = service.variables() + query.variables,
            responseType = InfraLogPage::class.java,
        )
    }

    override fun getServiceMetrics(
        service: InfraServiceRef,
        period: VmMetricsPeriod,
    ): List<VmMetricSample>? =
        caller
            .getOrNull(
                operation = "service.metrics",
                uri = "$SERVICE_URI/metrics?period={period}",
                uriVariables = service.variables() + ("period" to period.wire()),
                responseType = InfraMetrics::class.java,
            )?.points
            ?.map { it.toSample() }

    override fun deleteEnvironment(
        appId: String,
        envId: String,
        idempotencyKey: String,
    ): InfraJobAccepted =
        caller.delete(
            operation = "env.delete",
            uri = "/apps/{appId}/envs/{envId}",
            uriVariables = mapOf("appId" to appId, "envId" to envId),
            headers = mapOf(IDEMPOTENCY_KEY to idempotencyKey),
            responseType = InfraJobAccepted::class.java,
        )

    override fun deleteApp(
        appId: String,
        idempotencyKey: String,
    ): InfraJobAccepted =
        caller.delete(
            operation = "app.delete",
            uri = "/apps/{appId}",
            uriVariables = mapOf("appId" to appId),
            headers = mapOf(IDEMPOTENCY_KEY to idempotencyKey),
            responseType = InfraJobAccepted::class.java,
        )

    private fun InfraServiceRef.variables(): Map<String, Any> = mapOf("appId" to appId, "envId" to envId, "serviceId" to serviceId)

    private fun VmMetricsPeriod.wire(): String =
        when (this) {
            VmMetricsPeriod.HOUR -> "hour"
            VmMetricsPeriod.DAY -> "day"
        }

    private companion object {
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
        const val SERVICE_URI = "/apps/{appId}/envs/{envId}/services/{serviceId}"
    }
}
