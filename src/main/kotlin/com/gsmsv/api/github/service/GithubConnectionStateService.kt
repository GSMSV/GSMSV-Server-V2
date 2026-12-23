package com.gsmsv.api.github.service

import com.gsmsv.api.github.domain.GithubConnectionState
import com.gsmsv.api.github.repository.GithubConnectionStateRepository
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64

/**
 * GitHub 연결 시작의 1회용 state(5분)를 발급하고 콜백에서 한 번만 소모하게 한다 (Contracts-V2 `openapi/github.yaml`).
 *
 * 값은 SecureRandom 32바이트(Base64url)이고, DB에는 SHA-256 해시만 저장한다.
 */
@Service
class GithubConnectionStateService(
    private val repository: GithubConnectionStateRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val random = SecureRandom()

    @Transactional
    fun issue(
        connectionId: String,
        redirect: String?,
    ): String {
        val state = randomValue()
        val now = clock.instant()
        repository.save(sha256(state), connectionId, sanitizeRedirect(redirect), now, now.plus(STATE_TTL))
        return state
    }

    /** state를 소모한다. 없거나 이미 썼거나 만료됐으면 [ErrorCode.OAUTH_STATE_INVALID] */
    @Transactional
    fun consume(state: String): GithubConnectionState =
        repository.consume(sha256(state), clock.instant()) ?: throw BusinessException(ErrorCode.OAUTH_STATE_INVALID)

    /** 만료된 state를 지우고 지운 개수를 돌려준다 */
    @Transactional
    fun deleteExpired(): Int = repository.deleteExpired(clock.instant())

    private fun randomValue(): String {
        val bytes = ByteArray(VALUE_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        val STATE_TTL: Duration = Duration.ofMinutes(5)
        private const val VALUE_BYTES = 32
        private const val DEFAULT_REDIRECT = "/"
        private const val MAX_REDIRECT_LENGTH = 512
        private val ENCODED_PATH_SEPARATOR = Regex("(?i)%2f|%5c")

        /**
         * 연결이 끝난 뒤 돌아갈 경로를 정리한다. 열린 리다이렉트를 막으려고 `/`로 시작하고 `//`·`/\`로 시작하지 않는
         * 상대 경로만 받는다 ([com.gsmsv.api.auth.service.LoginStateService.sanitizeRedirect]와 같은 규칙).
         * 규칙에 맞지 않거나 없으면 `/`다.
         */
        fun sanitizeRedirect(redirect: String?): String {
            if (redirect == null || redirect.length > MAX_REDIRECT_LENGTH) return DEFAULT_REDIRECT
            val valid =
                redirect.startsWith("/") &&
                    !redirect.startsWith("//") &&
                    !redirect.startsWith("/\\") &&
                    !redirect.contains('#') &&
                    !ENCODED_PATH_SEPARATOR.containsMatchIn(redirect) &&
                    redirect.none { it == '\\' || it.isISOControl() }
            return if (valid) redirect else DEFAULT_REDIRECT
        }

        fun sha256(value: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
