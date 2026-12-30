package com.gsmsv.api.infra.build

import com.gsmsv.api.infra.GoApiCaller
import com.gsmsv.api.infra.config.InfraProfiles
import com.gsmsv.api.infra.job.InfraJobAccepted
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/** 실제 Go 연동. `dev`·`local`이 아닌 프로필에서 쓴다 */
@Component
@Profile(InfraProfiles.REAL)
class HttpBuildInfraClient(
    goRestClient: RestClient,
) : BuildInfraClient {
    private val caller = GoApiCaller(goRestClient)

    override fun createBuild(
        request: InfraBuildRequest,
        idempotencyKey: String,
    ): InfraJobAccepted =
        caller.post(
            operation = "build.create",
            uri = "/builds",
            uriVariables = emptyMap(),
            headers = mapOf(IDEMPOTENCY_KEY to idempotencyKey),
            body = request,
            responseType = InfraJobAccepted::class.java,
        )

    override fun getBuild(deploymentId: String): InfraBuildState? =
        caller.getOrNull(
            operation = "build.get",
            uri = "/builds/{deploymentId}",
            uriVariables = mapOf("deploymentId" to deploymentId),
            responseType = InfraBuildState::class.java,
        )

    override fun getBuildLogs(
        deploymentId: String,
        cursor: String?,
        limit: Int?,
    ): InfraLogPage? {
        val query = LogQuery(cursor, limit)
        return caller.getOrNull(
            operation = "build.logs",
            uri = "/builds/{deploymentId}/logs" + query.template,
            uriVariables = mapOf("deploymentId" to deploymentId) + query.variables,
            responseType = InfraLogPage::class.java,
        )
    }

    private companion object {
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
    }
}

/** 로그 조회의 `cursor`·`limit` 쿼리. 값은 URI 변수로 넘겨 인코딩을 [RestClient]에 맡긴다 */
internal class LogQuery(
    cursor: String?,
    limit: Int?,
) {
    val variables: Map<String, Any> =
        buildMap {
            cursor?.let { put("cursor", it) }
            limit?.let { put("limit", it) }
        }

    val template: String =
        if (variables.isEmpty()) "" else variables.keys.joinToString("&", prefix = "?") { "$it={$it}" }
}
