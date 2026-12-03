package com.gsmsv.api.github.service

import com.gsmsv.api.github.client.GithubAppClient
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

    /** `connected`가 아니면 409 CONFLICT (app-service.yaml의 "연결이 connected가 아니면 CONFLICT" 선례와 같다) */
    private fun requireConnectedInstallation(connection: GithubConnection): String {
        if (connection.status != GithubConnectionStatus.CONNECTED) {
            throw BusinessException(ErrorCode.CONFLICT, message = "GitHub 연결이 연결된 상태가 아닙니다.")
        }
        return requireNotNull(connection.installationId) { "connected 연결에는 installationId가 있어야 합니다." }
    }
}
