package com.gsmsv.api.app.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonUnwrapped
import com.gsmsv.api.global.json.Patchable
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
        val registryAuth: Patchable<RegistryAuthRequest> = Patchable.absent(),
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

data class UpdateServiceRequest(
    @field:Size(max = 30)
    val name: String? = null,
    @field:Valid
    val source: CreateServiceSourceRequest? = null,
    val startCommand: Patchable<String> = Patchable.absent(),
    @JsonProperty("public")
    val isPublic: Boolean? = null,
    val subdomain: Patchable<String> = Patchable.absent(),
    val healthcheckPath: Patchable<String> = Patchable.absent(),
    val preDeployCommand: Patchable<String> = Patchable.absent(),
    @field:Min(1)
    @field:Max(1800)
    val preDeployTimeoutSec: Int? = null,
) {
    val hasAnyField: Boolean
        get() =
            name != null || source != null || isPublic != null || preDeployTimeoutSec != null ||
                startCommand.isPresent || subdomain.isPresent || healthcheckPath.isPresent || preDeployCommand.isPresent
}

data class UpdateServiceResponse(
    @get:JsonUnwrapped
    val detail: ServiceDetailResponse,
    val overriddenByConfigFile: List<String> = emptyList(),
)

/** 8.10 삭제 응답의 `resource`. 계약 `ServiceOperationResponse` */
data class ServiceOperationResource(
    val id: String,
    val status: String,
)
