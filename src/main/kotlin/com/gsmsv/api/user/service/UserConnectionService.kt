package com.gsmsv.api.user.service

import com.gsmsv.api.auth.config.AuthProperties
import com.gsmsv.api.auth.service.LoginStateService
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.user.client.OAuthProviderClient
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.repository.UserConnectionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder

@Service
class UserConnectionService(
    private val clients: List<OAuthProviderClient>,
    private val stateService: LoginStateService,
    private val connectionRepository: UserConnectionRepository,
    private val writer: UserConnectionWriter,
    private val frontendUrl: AuthProperties,
    private val userService: UserService,
) : UserConnectionReader {
    @Transactional
    fun startAuthorization(
        userId: String,
        provider: ConnectionProvider,
    ): String {
        val client = clientFor(provider)
        return stateService.issueConnectionState(userId, provider.name, client::authorizationUri)
    }

    fun handleCallback(
        provider: ConnectionProvider,
        code: String?,
        state: String?,
        providerError: String?,
    ): String {
        val result =
            try {
                val userId =
                    state?.takeIf(String::isNotBlank)?.let { stateService.consumeConnectionState(it, provider.name) }
                        ?: throw BusinessException(ErrorCode.OAUTH_STATE_INVALID)
                if (!providerError.isNullOrBlank() || code.isNullOrBlank()) {
                    throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
                }
                writer.link(userId, provider, clientFor(provider).fetchIdentity(code))
                null
            } catch (exception: BusinessException) {
                callbackError(exception.errorCode)
            }
        return callbackRedirect(provider, result)
    }

    @Transactional
    fun disconnect(
        userId: String,
        provider: ConnectionProvider,
    ) {
        writer.disconnect(userId, provider)
    }

    @Transactional(readOnly = true)
    override fun findConnections(userId: String): Connections =
        Connections(
            github = connectionRepository.existsByUserIdAndProvider(userId, ConnectionProvider.GITHUB),
            discord = connectionRepository.existsByUserIdAndProvider(userId, ConnectionProvider.DISCORD),
        )

    @Transactional(readOnly = true)
    fun isConnected(
        userId: String,
        provider: ConnectionProvider,
    ): Boolean = connectionRepository.existsByUserIdAndProvider(userId, provider)

    @Transactional(readOnly = true)
    fun findUserIdByExternalId(
        provider: ConnectionProvider,
        externalUserId: String,
    ): String? = connectionRepository.findByProviderAndExternalUserId(provider, externalUserId)?.userId

    @Transactional(readOnly = true)
    fun findActorByExternalId(
        provider: ConnectionProvider,
        externalUserId: String,
    ) = connectionRepository
        .findByProviderAndExternalUserId(provider, externalUserId)
        ?.userId
        ?.let(userService::findAuthorizationActorById)

    private fun clientFor(provider: ConnectionProvider): OAuthProviderClient =
        clients.singleOrNull { it.provider == provider } ?: throw BusinessException(ErrorCode.INTERNAL)

    private fun callbackError(errorCode: ErrorCode): String =
        when (errorCode) {
            ErrorCode.OAUTH_STATE_INVALID,
            ErrorCode.ALREADY_LINKED,
            ErrorCode.CONNECTION_EXISTS,
            ErrorCode.OAUTH_EXCHANGE_FAILED,
            -> errorCode.name

            ErrorCode.UPSTREAM_UNAVAILABLE -> ErrorCode.OAUTH_EXCHANGE_FAILED.name

            else -> ErrorCode.OAUTH_EXCHANGE_FAILED.name
        }

    private fun callbackRedirect(
        provider: ConnectionProvider,
        error: String?,
    ): String {
        val builder =
            UriComponentsBuilder
                .fromUriString(frontendUrl.frontendUrl)
                .replacePath("/settings/account/connections")
                .replaceQuery(null)
                .fragment(null)
        if (error == null) {
            builder.queryParam(provider.queryKey, "connected")
        } else {
            builder.queryParam("error", error)
        }
        return builder.build().encode().toUriString()
    }
}
