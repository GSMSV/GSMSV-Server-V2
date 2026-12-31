package com.gsmsv.api.infra.health

import com.gsmsv.api.infra.GoApiCaller
import com.gsmsv.api.infra.config.InfraProfiles
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/** 실제 Go 연동. `dev`·`local`이 아닌 프로필에서 쓴다 */
@Component
@Profile(InfraProfiles.REAL)
class HttpInfraHealthClient(
    goRestClient: RestClient,
) : InfraHealthClient {
    private val caller = GoApiCaller(goRestClient)

    override fun bootId(): String =
        caller
            .get(
                operation = "health.get",
                uri = "/healthz",
                uriVariables = emptyMap(),
                responseType = InfraHealth::class.java,
            ).bootId
}
