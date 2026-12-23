package com.gsmsv.api.user.client

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

@Configuration
class OAuthRestClientConfig {
    @Bean
    fun oauthRestClient(): RestClient =
        RestClient
            .builder()
            .requestFactory(
                JdkClientHttpRequestFactory(
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                ).apply { setReadTimeout(Duration.ofSeconds(5)) },
            ).build()

    @Bean
    fun githubOAuthClient(
        properties: com.gsmsv.api.user.config.OAuthConnectionProperties,
        @Qualifier("oauthRestClient") restClient: RestClient,
    ) = GitHubOAuthClient(properties, restClient)

    @Bean
    fun discordOAuthClient(
        properties: com.gsmsv.api.user.config.OAuthConnectionProperties,
        @Qualifier("oauthRestClient") restClient: RestClient,
    ) = DiscordOAuthClient(properties, restClient)
}
