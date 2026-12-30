package com.gsmsv.api.github.service

import com.gsmsv.api.github.client.GithubAppClient
import com.gsmsv.api.github.client.GithubRepositoryInfo
import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.domain.GithubConnectionStatus
import com.gsmsv.api.github.domain.toConnectionOwnerType
import com.gsmsv.api.github.dto.GithubBranchResponse
import com.gsmsv.api.github.dto.GithubConnectionSummaryResponse
import com.gsmsv.api.github.dto.GithubRepositoryResponse
import com.gsmsv.api.github.repository.GithubConnectionRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.user.service.UserService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 8.35·8.39 조회 흐름. 목록은 DB, 저장소·브랜치는 그때그때 GitHub API에서 읽는다. */
@Service
class GithubConnectionQueryService(
    private val repository: GithubConnectionRepository,
    private val githubAppClient: GithubAppClient,
    private val userService: UserService,
) {
    /** 연결 목록. 연결한 순서(오래된 순)로 커서 페이지를 나눈다. */
    @Transactional(readOnly = true)
    fun list(
        owner: Owner,
        page: CursorPageRequest,
    ): CursorPage<GithubConnectionSummaryResponse> {
        val cursor = page.decodedCursor()
        val rows =
            repository
                .findAllByOwnerTypeAndOwnerId(owner.toConnectionOwnerType(), owner.id)
                .sortedWith(compareBy<GithubConnection> { it.createdAt }.thenBy { it.id })
                .filter { cursor == null || it.createdAt > cursor.createdAt || (it.createdAt == cursor.createdAt && it.id > cursor.id) }
                .take(page.limit + 1)
        val names = userService.findSummariesByIds(rows.map { it.connectedByUserId })
        return CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }) {
            GithubConnectionSummaryResponse.from(it, names[it.connectedByUserId]?.name.orEmpty())
        }
    }

    @Transactional(readOnly = true)
    fun listRepositories(
        connection: GithubConnection,
        page: CursorPageRequest,
    ): CursorPage<GithubRepositoryResponse> {
        val result = githubAppClient.listRepositories(requireConnectedInstallation(connection), page.cursor, page.limit)
        return CursorPage(result.items.map(GithubRepositoryResponse::from), result.nextCursor)
    }

    @Transactional(readOnly = true)
    fun listBranches(
        connection: GithubConnection,
        repo: String,
        page: CursorPageRequest,
    ): CursorPage<GithubBranchResponse> {
        val result = githubAppClient.listBranches(requireConnectedInstallation(connection), repo, page.cursor, page.limit)
        return CursorPage(result.items.map(GithubBranchResponse::from), result.nextCursor)
    }

    /**
     * 다른 도메인(서비스 생성 등)이 GitHub 소스를 다시 확인할 때 쓴다 (app-service.yaml).
     * 이 앱 소유자의 것이 아닌 연결, 그 연결로 볼 수 없는 저장소는 모두 404(있는지 드러내지 않는다), connected가 아니면 409 GITHUB_CONNECTION_NOT_READY다.
     */
    @Transactional(readOnly = true)
    fun verifyForService(
        connectionId: String,
        owner: Owner,
        repo: String,
    ): GithubRepositoryInfo = githubAppClient.verifyRepository(loadConnectedInstallation(connectionId, owner), repo)

    /** 배포할 커밋을 정할 때 쓴다 (app-deployment.yaml). 연결 확인은 [verifyForService]와 같고, 브랜치를 볼 수 없으면 null이다 */
    @Transactional(readOnly = true)
    fun findBranchHead(
        connectionId: String,
        owner: Owner,
        repo: String,
        branch: String,
    ): String? = githubAppClient.findBranchHead(loadConnectedInstallation(connectionId, owner), repo, branch)

    /** 고른 커밋이 연결한 저장소의 그 브랜치에 있는지 확인한다. 연결 확인은 [verifyForService]와 같다 */
    @Transactional(readOnly = true)
    fun isCommitOnBranch(
        connectionId: String,
        owner: Owner,
        repo: String,
        branch: String,
        sha: String,
    ): Boolean = githubAppClient.isCommitOnBranch(loadConnectedInstallation(connectionId, owner), repo, branch, sha)

    private fun loadConnectedInstallation(
        connectionId: String,
        owner: Owner,
    ): String {
        IdParser.requireGithubConnectionId(connectionId)
        val connection = repository.findById(connectionId).orElse(null) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (connection.owner != owner) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        return requireConnectedInstallation(connection)
    }

    /** `connected`가 아니면 409 GITHUB_CONNECTION_NOT_READY (github.yaml·app-service.yaml·app-deployment.yaml) */
    private fun requireConnectedInstallation(connection: GithubConnection): String {
        if (connection.status != GithubConnectionStatus.CONNECTED) {
            throw BusinessException(
                ErrorCode.GITHUB_CONNECTION_NOT_READY,
                details = mapOf("connection_id" to connection.id, "status" to connection.status.value),
            )
        }
        return requireNotNull(connection.installationId) { "connected 연결에는 installationId가 있어야 합니다." }
    }
}
