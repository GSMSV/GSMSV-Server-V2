package com.gsmsv.api.user.client

import com.gsmsv.api.user.domain.ConnectionProvider

data class ExternalIdentity(
    val userId: String,
    val displayName: String,
)

interface OAuthProviderClient {
    val provider: ConnectionProvider

    fun authorizationUri(state: String): String

    fun fetchIdentity(code: String): ExternalIdentity
}
