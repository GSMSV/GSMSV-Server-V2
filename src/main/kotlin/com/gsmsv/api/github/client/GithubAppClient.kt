package com.gsmsv.api.github.client

import com.gsmsv.api.github.domain.GithubAccountType

/**
 * GitHub 앱 API 클라이언트 포트. 실제 호출은 [HttpGithubAppClient], 테스트는 [FakeGithubAppClient]를 쓴다.
 *
 * 토큰은 호출자에게 짧게 돌려줄 뿐 저장하지 않는다. 실패는 모두 `BusinessException`으로 던진다
 * (설치·사람 확인 실패는 [com.gsmsv.api.global.exception.ErrorCode.GITHUB_ACCOUNT_MISMATCH],
 * GitHub가 응답하지 않으면 [com.gsmsv.api.global.exception.ErrorCode.UPSTREAM_UNAVAILABLE],
 * 사용자 코드 교환 실패는 [com.gsmsv.api.global.exception.ErrorCode.OAUTH_EXCHANGE_FAILED]).
 */
interface GithubAppClient {
    /** 사용자 인가 코드를 GitHub 사용자 액세스 토큰으로 바꾸고 로그인 이름을 함께 돌려준다 */
    fun exchangeUserCode(code: String): GithubUser

    /** 설치 번호로 설치 계정(로그인 이름·종류)을 앱 JWT로 조회한다 */
    fun getInstallationAccount(installationId: String): GithubInstallationAccount

    /** [user]가 그 조직의 관리자인지 사용자 액세스 토큰으로 확인한다 */
    fun isOrganizationAdmin(
        organizationLogin: String,
        user: GithubUser,
    ): Boolean

    /** 설치로 볼 수 있는 저장소 목록을 설치 액세스 토큰으로 조회한다 */
    fun listRepositories(
        installationId: String,
        cursor: String?,
        limit: Int,
    ): GithubPage<GithubRepositoryInfo>

    /** 저장소 하나의 브랜치 목록을 설치 액세스 토큰으로 조회한다. 기본 브랜치 이름은 저장소 조회로 함께 확인한다 */
    fun listBranches(
        installationId: String,
        repo: String,
        cursor: String?,
        limit: Int,
    ): GithubPage<GithubBranchInfo>

    /** 설치로 그 저장소를 볼 수 있는지 설치 액세스 토큰으로 다시 확인한다. 볼 수 없으면(404) RESOURCE_NOT_FOUND다 */
    fun verifyRepository(
        installationId: String,
        repo: String,
    ): GithubRepositoryInfo

    /** 브랜치 최신 커밋의 SHA를 설치 액세스 토큰으로 조회한다. 저장소나 브랜치를 볼 수 없으면(404) null이다 */
    fun findBranchHead(
        installationId: String,
        repo: String,
        branch: String,
    ): String?

    /** [sha]가 [branch]의 최신 커밋이거나 그 조상인지 설치 액세스 토큰으로 확인한다. 그 저장소에 없는 커밋(404)이면 false다 */
    fun isCommitOnBranch(
        installationId: String,
        repo: String,
        branch: String,
        sha: String,
    ): Boolean
}

/** 사용자 코드 교환으로 얻은 신원. [accessToken]은 같은 요청 안에서만 쓰고 저장하지 않는다 */
data class GithubUser(
    val login: String,
    val accessToken: String,
) {
    override fun toString(): String = "GithubUser(login=$login)"
}

data class GithubInstallationAccount(
    val login: String,
    val type: GithubAccountType,
)

data class GithubRepositoryInfo(
    val fullName: String,
    val private: Boolean,
    val defaultBranch: String,
)

data class GithubBranchInfo(
    val name: String,
    val default: Boolean,
)

data class GithubPage<T>(
    val items: List<T>,
    val nextCursor: String?,
)
