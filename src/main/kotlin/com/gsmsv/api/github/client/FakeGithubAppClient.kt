package com.gsmsv.api.github.client

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * 실제 GitHub 호출 없이 쓰는 모의 구현 (`local`·`dev`, 테스트). `register*`로 응답을 미리 심어 둔다.
 *
 * [failWith]를 지정하면 다음 호출부터 모든 메서드가 그 오류로 실패한다.
 */
@Component
@Profile("local | dev")
class FakeGithubAppClient : GithubAppClient {
    private val users = ConcurrentHashMap<String, GithubUser>()
    private val installations = ConcurrentHashMap<String, GithubInstallationAccount>()
    private val organizationAdmins = ConcurrentHashMap<String, MutableSet<String>>()
    private val repositories = ConcurrentHashMap<String, List<GithubRepositoryInfo>>()
    private val branches = ConcurrentHashMap<String, List<GithubBranchInfo>>()

    // 브랜치마다 최신 커밋부터 조상 순서로 둔 커밋 목록. 첫 값이 최신 커밋이다
    private val branchCommits = ConcurrentHashMap<String, List<String>>()
    private val failure = AtomicReference<BusinessException?>(null)

    fun registerUser(
        code: String,
        user: GithubUser,
    ) {
        users[code] = user
    }

    fun registerInstallation(
        installationId: String,
        account: GithubInstallationAccount,
    ) {
        installations[installationId] = account
    }

    fun registerOrganizationAdmin(
        organizationLogin: String,
        login: String,
    ) {
        organizationAdmins.computeIfAbsent(organizationLogin) { mutableSetOf() }.add(login)
    }

    fun registerRepositories(
        installationId: String,
        items: List<GithubRepositoryInfo>,
    ) {
        repositories[installationId] = items
    }

    fun registerBranches(
        installationId: String,
        repo: String,
        items: List<GithubBranchInfo>,
    ) {
        branches[branchKey(installationId, repo)] = items
    }

    fun registerBranchCommits(
        installationId: String,
        repo: String,
        branch: String,
        commitsFromHead: List<String>,
    ) {
        branchCommits[branchCommitKey(installationId, repo, branch)] = commitsFromHead
    }

    fun failWith(error: BusinessException?) {
        failure.set(error)
    }

    fun reset() {
        users.clear()
        installations.clear()
        organizationAdmins.clear()
        repositories.clear()
        branches.clear()
        branchCommits.clear()
        failure.set(null)
    }

    override fun exchangeUserCode(code: String): GithubUser {
        checkFailure()
        return users[code] ?: throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
    }

    override fun getInstallationAccount(installationId: String): GithubInstallationAccount {
        checkFailure()
        return installations[installationId] ?: throw BusinessException(ErrorCode.GITHUB_ACCOUNT_MISMATCH)
    }

    override fun isOrganizationAdmin(
        organizationLogin: String,
        user: GithubUser,
    ): Boolean {
        checkFailure()
        return organizationAdmins[organizationLogin]?.contains(user.login) == true
    }

    override fun listRepositories(
        installationId: String,
        cursor: String?,
        limit: Int,
    ): GithubPage<GithubRepositoryInfo> {
        checkFailure()
        return paginate(repositories[installationId].orEmpty(), cursor, limit)
    }

    override fun listBranches(
        installationId: String,
        repo: String,
        cursor: String?,
        limit: Int,
    ): GithubPage<GithubBranchInfo> {
        checkFailure()
        return paginate(branches[branchKey(installationId, repo)].orEmpty(), cursor, limit)
    }

    override fun verifyRepository(
        installationId: String,
        repo: String,
    ): GithubRepositoryInfo {
        checkFailure()
        return repositories[installationId].orEmpty().find { it.fullName == repo }
            ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
    }

    override fun findBranchHead(
        installationId: String,
        repo: String,
        branch: String,
    ): String? {
        checkFailure()
        return branchCommits[branchCommitKey(installationId, repo, branch)]?.firstOrNull()
    }

    override fun isCommitOnBranch(
        installationId: String,
        repo: String,
        branch: String,
        sha: String,
    ): Boolean {
        checkFailure()
        return branchCommits[branchCommitKey(installationId, repo, branch)].orEmpty().contains(sha)
    }

    private fun checkFailure() {
        failure.get()?.let { throw it }
    }

    private fun <T> paginate(
        all: List<T>,
        cursor: String?,
        limit: Int,
    ): GithubPage<T> {
        val start = cursor?.toIntOrNull() ?: 0
        val end = (start + limit).coerceAtMost(all.size)
        val next = if (end < all.size) end.toString() else null
        return GithubPage(if (start >= all.size) emptyList() else all.subList(start, end), next)
    }

    private fun branchKey(
        installationId: String,
        repo: String,
    ) = "$installationId:$repo"

    private fun branchCommitKey(
        installationId: String,
        repo: String,
        branch: String,
    ) = "$installationId:$repo:$branch"
}
