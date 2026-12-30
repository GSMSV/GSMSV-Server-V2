package com.gsmsv.api.github.client

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient

/** [HttpGithubAppClient]를 만든다. `local`·`dev`에서는 [FakeGithubAppClient]를 쓰므로 설정이 없어도 된다 */
@Configuration
@EnableConfigurationProperties(GithubAppProperties::class)
@Profile("!local & !dev")
class GithubAppClientConfig {
    @Bean
    fun githubAppClient(properties: GithubAppProperties): HttpGithubAppClient {
        val requestFactory =
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.connectTimeout).build(),
            ).apply { setReadTimeout(properties.readTimeout) }
        val base = RestClient.builder().requestFactory(requestFactory)
        return HttpGithubAppClient(
            properties,
            base.clone().baseUrl("https://api.github.com").build(),
            base.clone().baseUrl("https://github.com").build(),
        )
    }
}
