package com.gsmsv.api.user.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("gsmsv.user.connections")
data class OAuthConnectionProperties(
    val github: OAuthClientRegistration = OAuthClientRegistration(),
    val discord: OAuthClientRegistration = OAuthClientRegistration(),
)

data class OAuthClientRegistration(
    val clientId: String = "",
    val clientSecret: String = "",
    val redirectUri: String = "",
) {
    override fun toString(): String = "OAuthClientRegistration(clientId=$clientId, clientSecret=***, redirectUri=$redirectUri)"
}
