package com.gsmsv.api.app.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

data class CreateServiceRequest(
    @field:NotBlank
    @field:Size(max = 30)
    val name: String,
    @field:NotBlank
    @field:Pattern(regexp = "web|worker", message = "web, worker 중 하나여야 합니다.")
    val type: String,
    @field:Valid
    val source: CreateServiceSourceRequest,
    val startCommand: String? = null,
    @JsonProperty("public")
    val isPublic: Boolean = false,
    val subdomain: String? = null,
    val healthcheckPath: String? = null,
    val preDeployCommand: String? = null,
    @field:Min(1)
    @field:Max(1800)
    val preDeployTimeoutSec: Int = 600,
)

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(value = CreateServiceSourceRequest.Github::class, name = "github"),
    JsonSubTypes.Type(value = CreateServiceSourceRequest.Image::class, name = "image"),
    JsonSubTypes.Type(value = CreateServiceSourceRequest.Archive::class, name = "archive"),
)
sealed interface CreateServiceSourceRequest {
    data class Github(
        @field:NotBlank
        val connectionId: String,
        @field:NotBlank
        @field:Pattern(regexp = "^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$", message = "owner/repo 형식이어야 합니다.")
        val repo: String,
        val rootDir: String? = null,
        val watchPaths: List<String> = emptyList(),
    ) : CreateServiceSourceRequest

    data class Image(
        @field:NotBlank
        val image: String,
        @field:Valid
        val registryAuth: RegistryAuthRequest? = null,
    ) : CreateServiceSourceRequest

    data object Archive : CreateServiceSourceRequest
}

data class RegistryAuthRequest(
    @field:NotBlank
    val username: String,
    @field:NotBlank
    val password: String,
)

data class ServiceCreatedResponse(
    val id: String,
    val name: String,
    val type: String,
)
