package com.gsmsv.api.user.client

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.user.config.OAuthConnectionProperties
import com.gsmsv.api.user.domain.ConnectionProvider
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

class GitHubOAuthClient(
    private val properties: OAuthConnectionProperties,
    private val restClient: RestClient,
) : OAuthProviderClient {
    override val provider = ConnectionProvider.GITHUB
    private val mapper = JsonMapper.builder().findAndAddModules().build()

    override fun authorizationUri(state: String): String {
        val registration = properties.github
        requireConfigured(registration.clientId, registration.redirectUri)
        return UriComponentsBuilder
            .fromUriString(AUTHORIZATION_URL)
            .queryParam("client_id", registration.clientId)
            .queryParam("redirect_uri", registration.redirectUri)
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString()
    }

    override fun fetchIdentity(code: String): ExternalIdentity {
        val registration = properties.github
        requireConfigured(registration.clientId, registration.clientSecret, registration.redirectUri)
        try {
            val form =
                LinkedMultiValueMap<String, String>().apply {
                    add("client_id", registration.clientId)
                    add("client_secret", registration.clientSecret)
                    add("code", code)
                    add("redirect_uri", registration.redirectUri)
                }
            val tokenBody =
                restClient
                    .post()
                    .uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(String::class.java)
                    ?: throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
            val token = mapper.readValue(tokenBody, GitHubToken::class.java).accessToken
            if (token.isBlank()) throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)

            val userBody =
                restClient
                    .get()
                    .uri(USER_URL)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(String::class.java)
                    ?: throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
            val user = mapper.readValue(userBody, GitHubUser::class.java)
            val displayName = user.name?.takeIf(String::isNotBlank) ?: user.login
            if (user.id <= 0 || displayName.isBlank() || displayName.length > 255) {
                throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
            }
            return ExternalIdentity(user.id.toString(), displayName)
        } catch (exception: BusinessException) {
            throw exception
        } catch (exception: RestClientResponseException) {
            throw providerError(exception.statusCode.value())
        } catch (_: RestClientException) {
            throw BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        } catch (_: JacksonException) {
            throw BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        }
    }

    private fun requireConfigured(vararg values: String) {
        if (values.any(String::isBlank)) throw BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
    }

    private fun providerError(status: Int): BusinessException =
        if (status >= 500) BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE) else BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class GitHubToken(
        @param:JsonProperty("access_token") val accessToken: String,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class GitHubUser(
        val id: Long,
        val login: String,
        val name: String?,
    )

    private companion object {
        const val AUTHORIZATION_URL = "https://github.com/login/oauth/authorize"
        const val TOKEN_URL = "https://github.com/login/oauth/access_token"
        const val USER_URL = "https://api.github.com/user"
    }
}
