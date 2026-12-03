package com.gsmsv.api.github.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.github.client.GithubBranchInfo
import com.gsmsv.api.github.client.GithubRepositoryInfo
import com.gsmsv.api.github.domain.GithubConnection
import java.time.Instant

data class GithubAccountResponse(
    val login: String,
    val type: String,
)

data class GithubConnectionSummaryResponse(
    val id: String,
    val githubAccount: GithubAccountResponse?,
    val status: String,
    val connectedBy: String,
    val connectedAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(
            connection: GithubConnection,
            connectedByName: String,
        ) = GithubConnectionSummaryResponse(
            id = connection.id,
            githubAccount =
                connection.githubLogin?.let { login ->
                    GithubAccountResponse(login, requireNotNull(connection.githubAccountType).value)
                },
            status = connection.status.value,
            connectedBy = connectedByName,
            connectedAt = connection.createdAt,
            updatedAt = connection.updatedAt,
        )
    }
}

data class GithubConnectionStartResponse(
    val id: String,
    val status: String,
    val authorizeUrl: String,
)

data class StartGithubConnectionRequest(
    val redirect: String? = null,
)

data class GithubRepositoryResponse(
    val fullName: String,
    @get:JsonProperty("private")
    val isPrivate: Boolean,
    val defaultBranch: String,
) {
    companion object {
        fun from(info: GithubRepositoryInfo) = GithubRepositoryResponse(info.fullName, info.private, info.defaultBranch)
    }
}

data class GithubBranchResponse(
    val name: String,
    val default: Boolean,
) {
    companion object {
        fun from(info: GithubBranchInfo) = GithubBranchResponse(info.name, info.default)
    }
}
