package com.gsmsv.api.global.idempotency

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.security.AuthenticatedUser
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.util.ContentCachingResponseWrapper
import org.springframework.web.util.WebUtils
import java.security.MessageDigest

/**
 * [Idempotent] 엔드포인트에서 `Idempotency-Key`를 처리한다.
 *
 * 처리 전에 키를 점유하거나 저장한 응답을 돌려주고, 처리 뒤 2xx면 응답을 저장하고 아니면 점유를 푼다.
 * 오류 응답은 저장하지 않는다. 입력 오류는 다시 보내도 같은 오류이고, 일시적인 오류는 다시 시도할 수 있어야 하기 때문이다.
 */
class IdempotencyInterceptor(
    private val service: IdempotencyService,
) : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (handler !is HandlerMethod || !handler.hasMethodAnnotation(Idempotent::class.java)) return true
        val key = request.getHeader(HEADER) ?: return true
        // 인증이 필요한 엔드포인트에만 붙인다. 인증이 없으면 보안 필터가 이미 막았다
        val userId = currentUserId() ?: return true
        val cachedRequest = WebUtils.getNativeRequest(request, CachedBodyRequest::class.java) ?: return true
        if (!VALID_KEY.matches(key)) {
            throw BusinessException(ErrorCode.INVALID_REQUEST, details = mapOf("header" to HEADER))
        }
        // 큰 본문은 같은 요청인지 가릴 수 없다. 멱등을 기대한 요청을 그냥 처리하면 중복될 수 있어 거절한다
        val body =
            cachedRequest.body
                ?: throw BusinessException(ErrorCode.INVALID_REQUEST, message = BODY_TOO_LARGE_MESSAGE)

        return when (val result = service.claim(userId, key, requestHash(request, body))) {
            is ClaimResult.Claimed -> {
                request.setAttribute(CLAIM_ATTRIBUTE, ClaimedKey(userId, key, result))
                true
            }

            is ClaimResult.Replay -> {
                replay(response, result.response)
                false
            }

            ClaimResult.Mismatch -> {
                throw BusinessException(ErrorCode.IDEMPOTENCY_KEY_REUSED)
            }

            ClaimResult.InProgress -> {
                throw BusinessException(ErrorCode.CONFLICT, message = IN_PROGRESS_MESSAGE)
            }
        }
    }

    override fun afterCompletion(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
        ex: Exception?,
    ) {
        val claimed = request.getAttribute(CLAIM_ATTRIBUTE) as? ClaimedKey ?: return
        val cachedResponse = WebUtils.getNativeResponse(response, ContentCachingResponseWrapper::class.java)
        if (ex == null && response.status in SUCCESS && cachedResponse != null) {
            val stored =
                StoredResponse(
                    status = response.status,
                    contentType = response.contentType,
                    location = response.getHeader(HttpHeaders.LOCATION),
                    body = cachedResponse.contentAsByteArray,
                )
            service.complete(claimed.userId, claimed.key, claimed.claim, stored)
        } else {
            service.release(claimed.userId, claimed.key, claimed.claim)
        }
    }

    private fun replay(
        response: HttpServletResponse,
        stored: StoredResponse,
    ) {
        response.status = stored.status
        stored.contentType?.let { response.contentType = it }
        stored.location?.let { response.setHeader(HttpHeaders.LOCATION, it) }
        response.outputStream.write(stored.body)
    }

    private fun currentUserId(): String? = (SecurityContextHolder.getContext().authentication?.principal as? AuthenticatedUser)?.userId

    private class ClaimedKey(
        val userId: String,
        val key: String,
        val claim: ClaimResult.Claimed,
    )

    companion object {
        const val HEADER = "Idempotency-Key"

        // 키는 DB에 그대로 저장한다. 내부 API의 멱등 키와 같은 글자·길이로 제한한다
        private val VALID_KEY = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val SUCCESS = 200..299
        private const val CLAIM_ATTRIBUTE = "com.gsmsv.api.idempotencyClaim"
        private const val IN_PROGRESS_MESSAGE = "같은 Idempotency-Key의 요청을 아직 처리하고 있습니다."
        private const val BODY_TOO_LARGE_MESSAGE = "Idempotency-Key를 붙인 요청의 본문이 너무 큽니다."

        /** 메서드·경로·쿼리·본문이 모두 같아야 같은 요청이다 */
        internal fun requestHash(
            request: HttpServletRequest,
            body: ByteArray,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("${request.method} ${request.requestURI}?${request.queryString.orEmpty()}\n".toByteArray())
            digest.update(body)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
