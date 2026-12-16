package com.gsmsv.api.github.client

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.github.domain.GithubAccountType
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.core.JacksonException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import java.security.KeyFactory
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

private val log = KotlinLogging.logger {}

/**
 * GitHub 앱 API 실제 구현 (https://docs.github.com/en/apps). 테스트에서는 [FakeGithubAppClient]를 쓴다.
 *
 * 설치 액세스 토큰은 메모리에만, 만료 전까지 짧게 캐시한다. 앱 JWT·사용자·설치 토큰은 로그나 예외 메시지에 남기지 않는다.
 * 실패 매핑: 4xx는 호출마다 다르게 보고(아래 각 메서드), 5xx·타임아웃·연결 실패·깨진 응답은 모두 `UPSTREAM_UNAVAILABLE`이다.
 */
class HttpGithubAppClient(
    private val properties: GithubAppProperties,
    private val apiClient: RestClient,
    private val oauthClient: RestClient,
    private val clock: Clock = Clock.systemUTC(),
) : GithubAppClient {
    private val mapper: JsonMapper = JsonMapper.builder().findAndAddModules().build()
    private val privateKey: RSAPrivateKey by lazy { parsePrivateKey(properties.privateKey) }
    private val installationTokens = ConcurrentHashMap<String, CachedToken>()

    override fun exchangeUserCode(code: String): GithubUser {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add("client_id", properties.oauthClientId)
                add("client_secret", properties.oauthClientSecret)
                add("code", code)
            }
        val body =
            try {
                call("exchange-user-code") {
                    oauthClient
                        .post()
                        .uri("/login/oauth/access_token")
                        .header(HttpHeaders.ACCEPT, "application/json")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form)
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
            }
        val token = mapper.readValue(body, OAuthAccessTokenResponse::class.java).accessToken
        if (token.isNullOrBlank()) throw BusinessException(ErrorCode.OAUTH_EXCHANGE_FAILED)
        val userBody =
            try {
                call("get-user") {
                    apiClient
                        .get()
                        .uri("/user")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                throw upstreamUnavailable("get-user")
            }
        val login = mapper.readValue(userBody, GithubUserResponse::class.java).login
        return GithubUser(login, token)
    }

    /** GitHub가 설치를 모르면(404) 사람이 위조했을 수 있는 설치 번호라 계정 불일치로 본다 */
    override fun getInstallationAccount(installationId: String): GithubInstallationAccount {
        val body =
            try {
                call("get-installation") {
                    apiClient
                        .get()
                        .uri("/app/installations/{id}", installationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${appJwt()}")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                if (e.status == NOT_FOUND) throw BusinessException(ErrorCode.GITHUB_ACCOUNT_MISMATCH)
                throw upstreamUnavailable("get-installation")
            }
        val installation = mapper.readValue(body, GithubInstallationResponse::class.java)
        val type =
            if (installation.account.type.equals("Organization", ignoreCase = true)) {
                GithubAccountType.ORGANIZATION
            } else {
                GithubAccountType.USER
            }
        return GithubInstallationAccount(installation.account.login, type)
    }

    /** 404(멤버가 아님)는 실패가 아니라 "관리자가 아니다"다 */
    override fun isOrganizationAdmin(
        organizationLogin: String,
        user: GithubUser,
    ): Boolean {
        val body =
            try {
                call("get-org-membership") {
                    apiClient
                        .get()
                        .uri("/orgs/{org}/memberships/{username}", organizationLogin, user.login)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${user.accessToken}")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                if (e.status == NOT_FOUND) return false
                throw upstreamUnavailable("get-org-membership")
            }
        val membership = mapper.readValue(body, GithubOrgMembershipResponse::class.java)
        return membership.role.equals("admin", ignoreCase = true) && membership.state.equals("active", ignoreCase = true)
    }

    override fun listRepositories(
        installationId: String,
        cursor: String?,
        limit: Int,
    ): GithubPage<GithubRepositoryInfo> {
        val page = decodePage(cursor)
        val token = installationToken(installationId)
        val result =
            fetchPage("list-repositories", "/installation/repositories?per_page=$limit&page=$page", token) {
                mapper.readValue(it, GithubRepositoryListResponse::class.java).repositories
            }
        val items = result.items.map { GithubRepositoryInfo(it.fullName, it.private, it.defaultBranch) }
        return GithubPage(items, nextPageCursor(page, result.hasNext))
    }

    override fun listBranches(
        installationId: String,
        repo: String,
        cursor: String?,
        limit: Int,
    ): GithubPage<GithubBranchInfo> {
        val token = installationToken(installationId)
        val defaultBranch = fetchRepository(token, repo).defaultBranch
        val page = decodePage(cursor)
        val result =
            fetchPage("list-branches", "/repos/$repo/branches?per_page=$limit&page=$page", token) {
                mapper.readValue(it, object : TypeReference<List<GithubBranchResponse>>() {})
            }
        val items = result.items.map { GithubBranchInfo(it.name, it.name == defaultBranch) }
        return GithubPage(items, nextPageCursor(page, result.hasNext))
    }

    override fun verifyRepository(
        installationId: String,
        repo: String,
    ): GithubRepositoryInfo = fetchRepository(installationToken(installationId), repo)

    // 브랜치 이름에는 '/'가 들어갈 수 있어서 템플릿 변수로 넘겨 %2F로 인코딩한다. GitHub는 인코딩한 이름도 받는다
    override fun findBranchHead(
        installationId: String,
        repo: String,
        branch: String,
    ): String? {
        val token = installationToken(installationId)
        val body =
            try {
                call("get-branch") {
                    apiClient
                        .get()
                        .uri("/repos/$repo/branches/{branch}", branch)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                if (e.status == NOT_FOUND) return null
                throw upstreamUnavailable("get-branch")
            }
        return mapper.readValue(body, GithubBranchDetailResponse::class.java).commit.sha
    }

    /** base에 [sha], head에 [branch]를 두고 비교한다. head가 앞서거나 같으면 [sha]는 브랜치 최신 커밋이거나 그 조상이다 */
    override fun isCommitOnBranch(
        installationId: String,
        repo: String,
        branch: String,
        sha: String,
    ): Boolean {
        val token = installationToken(installationId)
        val body =
            try {
                call("compare-commits") {
                    apiClient
                        .get()
                        .uri("/repos/$repo/compare/{basehead}?per_page=1", "$sha...$branch")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                if (e.status == NOT_FOUND) return false
                throw upstreamUnavailable("compare-commits")
            }
        return mapper.readValue(body, GithubCompareResponse::class.java).status in COMMIT_ON_BRANCH_STATUSES
    }

    /** repo는 "owner/repo" 형태라 템플릿 변수로 넘기면 '/'가 %2F로 인코딩된다. 그대로 이어 붙인다 */
    private fun fetchRepository(
        token: String,
        repo: String,
    ): GithubRepositoryInfo {
        val body =
            try {
                call("get-repo") {
                    apiClient
                        .get()
                        .uri("/repos/$repo")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                throw clientErrorToResponse("get-repo", e.status)
            }
        val parsed = mapper.readValue(body, GithubRepositoryResponse::class.java)
        return GithubRepositoryInfo(parsed.fullName, parsed.private, parsed.defaultBranch)
    }

    private fun <T> fetchPage(
        operation: String,
        uri: String,
        token: String,
        parseBody: (String) -> List<T>,
    ): PageResult<T> =
        apiClient
            .get()
            .uri(uri)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
            .exchange { _, response ->
                if (!response.statusCode.is2xxSuccessful) {
                    val status = response.statusCode.value()
                    log.warn { "GitHub API 호출 실패: operation=$operation, status=$status" }
                    throw clientErrorToResponse(operation, status)
                }
                val body = response.bodyTo(String::class.java) ?: throw upstreamUnavailable(operation)
                val items =
                    try {
                        parseBody(body)
                    } catch (e: JacksonException) {
                        throw upstreamUnavailable(operation)
                    }
                val hasNext = response.headers.getFirst(HttpHeaders.LINK)?.contains("rel=\"next\"") == true
                PageResult(items, hasNext)
            }

    private fun appJwt(): String {
        val now = Instant.now(clock)
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(properties.appId)
                .issueTime(Date.from(now.minusSeconds(JWT_BACKDATE_SECONDS)))
                .expirationTime(Date.from(now.plusSeconds(JWT_TTL_SECONDS)))
                .build()
        val jwt = SignedJWT(JWSHeader(JWSAlgorithm.RS256), claims)
        jwt.sign(RSASSASigner(privateKey))
        return jwt.serialize()
    }

    private fun installationToken(installationId: String): String {
        val now = Instant.now(clock)
        installationTokens[installationId]?.let { cached ->
            if (cached.expiresAt.isAfter(now.plusSeconds(TOKEN_REFRESH_MARGIN_SECONDS))) return cached.token
        }
        val body =
            try {
                call("create-installation-token") {
                    apiClient
                        .post()
                        .uri("/app/installations/{id}/access_tokens", installationId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer ${appJwt()}")
                        .retrieve()
                        .body(String::class.java)
                }
            } catch (e: ClientErrorException) {
                throw upstreamUnavailable("create-installation-token")
            }
        val parsed = mapper.readValue(body, GithubInstallationTokenResponse::class.java)
        val cached = CachedToken(parsed.token, Instant.parse(parsed.expiresAt))
        installationTokens[installationId] = cached
        return cached.token
    }

    /**
     * 공통 호출. 2xx가 아니면 [ClientErrorException](4xx) 또는 [upstreamUnavailable](5xx)를 던진다.
     * 호출마다 4xx를 다르게 다뤄야 해서 변환은 호출한 곳에서 한다.
     */
    private fun call(
        operation: String,
        request: () -> String?,
    ): String {
        try {
            return request() ?: throw upstreamUnavailable(operation)
        } catch (e: RestClientResponseException) {
            val status = e.statusCode.value()
            log.warn { "GitHub API 호출 실패: operation=$operation, status=$status" }
            if (status in CLIENT_ERROR_RANGE) throw ClientErrorException(status)
            throw upstreamUnavailable(operation)
        } catch (e: RestClientException) {
            val causeType = e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName
            log.warn { "GitHub API 호출 실패: operation=$operation, cause=${e.javaClass.simpleName}, rootCause=$causeType" }
            throw upstreamUnavailable(operation)
        } catch (e: JacksonException) {
            throw upstreamUnavailable(operation)
        }
    }

    private fun upstreamUnavailable(operation: String): BusinessException {
        log.warn { "GitHub API 호출 실패: operation=$operation, reason=응답 없음" }
        return BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE, message = UNAVAILABLE_MESSAGE)
    }

    /** 404(연결로 볼 수 없는 저장소)는 UPSTREAM_UNAVAILABLE이 아니라 RESOURCE_NOT_FOUND다. 나머지 4xx는 그대로 업스트림 실패로 본다 */
    private fun clientErrorToResponse(
        operation: String,
        status: Int,
    ): BusinessException = if (status == NOT_FOUND) BusinessException(ErrorCode.RESOURCE_NOT_FOUND) else upstreamUnavailable(operation)

    private fun decodePage(cursor: String?): Int =
        cursor?.let { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8).toIntOrNull() ?: 1 } ?: 1

    private fun nextPageCursor(
        currentPage: Int,
        hasNext: Boolean,
    ): String? = if (hasNext) Base64.getUrlEncoder().withoutPadding().encodeToString((currentPage + 1).toString().toByteArray()) else null

    /** [call]이 4xx일 때만 던지는 내부 신호. 호출한 곳에서 잡아 상황에 맞는 오류로 바꾼다 */
    private class ClientErrorException(
        val status: Int,
    ) : RuntimeException()

    private data class CachedToken(
        val token: String,
        val expiresAt: Instant,
    )

    private data class PageResult<T>(
        val items: List<T>,
        val hasNext: Boolean,
    )

    private companion object {
        const val NOT_FOUND = 404
        const val JWT_BACKDATE_SECONDS = 60L
        const val JWT_TTL_SECONDS = 540L
        const val TOKEN_REFRESH_MARGIN_SECONDS = 30L
        const val UNAVAILABLE_MESSAGE = "GitHub API가 응답하지 않습니다."
        val CLIENT_ERROR_RANGE = 400..499
        val COMMIT_ON_BRANCH_STATUSES = setOf("ahead", "identical")

        fun parsePrivateKey(pem: String): RSAPrivateKey {
            val cleaned =
                pem
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replace(Regex("\\s"), "")
            val keySpec =
                try {
                    PKCS8EncodedKeySpec(Base64.getDecoder().decode(cleaned))
                } catch (e: IllegalArgumentException) {
                    throw IllegalStateException("gsmsv.github.private-key는 Base64 PEM이어야 합니다.", e)
                }
            return KeyFactory.getInstance("RSA").generatePrivate(keySpec) as RSAPrivateKey
        }
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
private data class OAuthAccessTokenResponse(
    @param:JsonProperty("access_token") val accessToken: String?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubUserResponse(
    val login: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubInstallationAccountResponse(
    val login: String,
    val type: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubInstallationResponse(
    val account: GithubInstallationAccountResponse,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubOrgMembershipResponse(
    val role: String,
    val state: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubInstallationTokenResponse(
    val token: String,
    @param:JsonProperty("expires_at") val expiresAt: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubRepositoryResponse(
    @param:JsonProperty("full_name") val fullName: String,
    val private: Boolean,
    @param:JsonProperty("default_branch") val defaultBranch: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubRepositoryListResponse(
    val repositories: List<GithubRepositoryResponse>,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubBranchResponse(
    val name: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubCommitRefResponse(
    val sha: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubBranchDetailResponse(
    val commit: GithubCommitRefResponse,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GithubCompareResponse(
    val status: String,
)
