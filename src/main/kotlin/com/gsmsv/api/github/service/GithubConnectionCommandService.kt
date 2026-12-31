package com.gsmsv.api.github.service

import com.gsmsv.api.auth.config.AuthProperties
import com.gsmsv.api.github.client.GithubAppClient
import com.gsmsv.api.github.client.GithubAppProperties
import com.gsmsv.api.github.client.GithubInstallationAccount
import com.gsmsv.api.github.client.GithubUser
import com.gsmsv.api.github.domain.GithubAccountType
import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.domain.GithubConnectionStatus
import com.gsmsv.api.github.domain.toConnectionOwnerType
import com.gsmsv.api.github.dto.GithubConnectionStartResponse
import com.gsmsv.api.github.repository.GithubConnectionRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder

private val log = KotlinLogging.logger {}

/** 8.35(시작·다시 연결)·8.37(콜백) 명령 흐름 (Contracts-V2 `openapi/github.yaml`). */
@Service
class GithubConnectionCommandService(
    private val repository: GithubConnectionRepository,
    private val stateService: GithubConnectionStateService,
    private val githubAppClient: GithubAppClient,
    private val teamMembershipReader: TeamMembershipReader,
    private val authProperties: AuthProperties,
    private val githubAppProperties: GithubAppProperties,
) {
    /** 연결 자리표시를 만들고 state를 발급한다. */
    @Transactional
    fun start(
        actor: RequestActor,
        owner: Owner,
        redirect: String?,
    ): GithubConnectionStartResponse {
        val connection = repository.save(GithubConnection.start(IdGenerator.githubConnectionId(), owner, actor.userId))
        return issueStartResponse(connection, redirect)
    }

    /** `failed`·`suspended`·`disconnected` 연결을 다시 `connecting`으로 돌리고 state를 새로 발급한다. */
    @Transactional
    fun reconnect(
        connection: GithubConnection,
        redirect: String?,
    ): GithubConnectionStartResponse {
        if (connection.status == GithubConnectionStatus.CONNECTED || connection.status == GithubConnectionStatus.CONNECTING) {
            throw BusinessException(ErrorCode.CONFLICT)
        }
        connection.beginReconnect()
        return issueStartResponse(connection, redirect)
    }

    @Transactional
    fun disconnect(connection: GithubConnection) {
        repository.delete(connection)
    }

    /**
     * 콜백을 처리하고 프론트로 보낼 주소를 돌려준다. 성공·실패 모두 302 흐름이라 예외를 밖으로 던지지 않는다
     * (`com.gsmsv.api.auth.service.LoginService.handleCallback`과 같은 방식).
     */
    @Transactional
    fun handleCallback(
        code: String?,
        installationId: String?,
        setupAction: String?,
        state: String?,
    ): String {
        val consumed =
            runCatching {
                val value = state?.takeIf { it.isNotBlank() } ?: throw BusinessException(ErrorCode.OAUTH_STATE_INVALID)
                stateService.consume(value)
            }
        val connectionState = consumed.getOrNull()
        val redirect = connectionState?.redirect ?: GithubConnectionStateService.sanitizeRedirect(null)
        if (connectionState == null) {
            val error = (consumed.exceptionOrNull() as? BusinessException)?.errorCode ?: ErrorCode.OAUTH_EXCHANGE_FAILED
            return failureUrl(redirect, error)
        }
        return try {
            successUrl(redirect, connect(connectionState.connectionId, code, installationId, setupAction))
        } catch (e: BusinessException) {
            failureUrl(redirect, e.errorCode)
        } catch (e: Exception) {
            // 콜백 예외 메시지에 외부 응답이나 요청 정보가 섞이지 않도록 종류만 기록한다
            log.error { "GitHub 연결 콜백 처리 실패: cause=${e.javaClass.simpleName}" }
            failureUrl(redirect, ErrorCode.OAUTH_EXCHANGE_FAILED)
        }
    }

    /** @return 최종 연결 id. 이미 같은 설치로 연결된 다른 연결이 있으면 그 연결의 id다(다시 연결한 것과 같다) */
    private fun connect(
        connectionId: String,
        code: String?,
        installationId: String?,
        setupAction: String?,
    ): String {
        val connection = repository.findById(connectionId).orElseThrow { BusinessException(ErrorCode.OAUTH_STATE_INVALID) }
        if (connection.status != GithubConnectionStatus.CONNECTING) {
            throw BusinessException(ErrorCode.OAUTH_STATE_INVALID)
        }
        if (code.isNullOrBlank() || installationId.isNullOrBlank() || setupAction.isNullOrBlank()) {
            markFailed(connection)
            throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
        }
        return try {
            val githubUser = githubAppClient.exchangeUserCode(code)
            val account = githubAppClient.getInstallationAccount(installationId)
            verifyAccountMatch(account, githubUser)
            verifyTeamRoleStillHolds(connection)
            absorbOrConfirm(connection, installationId, account, githubUser)
        } catch (e: BusinessException) {
            markFailed(connection)
            throw e
        }
    }

    private fun verifyAccountMatch(
        account: GithubInstallationAccount,
        user: GithubUser,
    ) {
        val matches =
            when (account.type) {
                GithubAccountType.USER -> account.login.equals(user.login, ignoreCase = true)
                GithubAccountType.ORGANIZATION -> githubAppClient.isOrganizationAdmin(account.login, user)
            }
        if (!matches) throw BusinessException(ErrorCode.GITHUB_ACCOUNT_MISMATCH)
    }

    /** 팀 연결은 시작할 때뿐 아니라 콜백이 돌아온 지금도 팀장·DevOps여야 한다(그동안 바뀔 수 있다) */
    private fun verifyTeamRoleStillHolds(connection: GithubConnection) {
        val owner = connection.owner
        if (owner !is Owner.Team) return
        val role = teamMembershipReader.findRole(owner.id, connection.connectedByUserId)
        if (role != TeamRole.LEADER && role != TeamRole.DEVOPS) throw BusinessException(ErrorCode.ACCESS_DENIED)
    }

    private fun absorbOrConfirm(
        connection: GithubConnection,
        installationId: String,
        account: GithubInstallationAccount,
        githubUser: GithubUser,
    ): String {
        val owner = connection.owner
        val existing =
            repository.findFirstByOwnerTypeAndOwnerIdAndInstallationIdAndIdNot(
                owner.toConnectionOwnerType(),
                owner.id,
                installationId,
                connection.id,
            )
        return if (existing != null) {
            existing.absorb(installationId, account.login, account.type)
            repository.delete(connection)
            existing.id
        } else {
            connection.confirmConnected(installationId, account.login, account.type)
            connection.id
        }
    }

    private fun markFailed(connection: GithubConnection) {
        if (connection.status == GithubConnectionStatus.CONNECTING) connection.markFailed()
    }

    private fun issueStartResponse(
        connection: GithubConnection,
        redirect: String?,
    ): GithubConnectionStartResponse {
        val state = stateService.issue(connection.id, redirect)
        return GithubConnectionStartResponse(connection.id, connection.status.value, authorizeUrl(state))
    }

    private fun authorizeUrl(state: String): String =
        UriComponentsBuilder
            .fromUriString("https://github.com/apps/${githubAppProperties.appSlug}/installations/new")
            .queryParam("state", "{state}")
            .encode()
            .buildAndExpand(mapOf("state" to state))
            .toUriString()

    private fun successUrl(
        redirect: String,
        connectionId: String,
    ): String =
        UriComponentsBuilder
            .fromUriString(authProperties.frontendUrl)
            .path(redirect)
            .queryParam("github", "connected")
            .queryParam("connection_id", "{id}")
            .encode()
            .buildAndExpand(mapOf("id" to connectionId))
            .toUriString()

    private fun failureUrl(
        redirect: String,
        error: ErrorCode,
    ): String =
        UriComponentsBuilder
            .fromUriString(authProperties.frontendUrl)
            .path(redirect)
            .queryParam("github", "failed")
            .queryParam("error", error.name)
            .encode()
            .build()
            .toUriString()
}
