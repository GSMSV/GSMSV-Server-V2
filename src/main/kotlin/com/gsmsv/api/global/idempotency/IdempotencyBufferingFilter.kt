package com.gsmsv.api.global.idempotency

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.ContentCachingResponseWrapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.io.SequenceInputStream
import java.nio.charset.Charset

/**
 * `Idempotency-Key`가 있는 변경 요청의 본문과 응답을 메모리에 담아 둔다.
 *
 * [IdempotencyInterceptor]가 본문으로 같은 요청인지 가리고, 2xx 응답을 저장할 수 있게 한다.
 * 보안 필터가 쓰는 오류 응답도 담겼다가 나가도록 보안 필터보다 먼저 실행한다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class IdempotencyBufferingFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.getHeader(IdempotencyInterceptor.HEADER) == null || request.method !in UNSAFE_METHODS

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val cachedResponse = ContentCachingResponseWrapper(response)
        try {
            filterChain.doFilter(CachedBodyRequest(request), cachedResponse)
        } finally {
            cachedResponse.copyBodyToResponse()
        }
    }

    private companion object {
        val UNSAFE_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")
    }
}

/**
 * 본문을 [MAX_BODY_BYTES]까지 읽어 두고, 몇 번이든 처음부터 다시 읽게 하는 요청.
 *
 * 인증 전에 실행되므로 큰 본문을 통째로 메모리에 올리지 않는다. 상한을 넘으면 [body]는 `null`이고,
 * 읽어 둔 앞부분 뒤에 남은 원래 본문을 이어 붙여 그대로 넘긴다.
 */
class CachedBodyRequest(
    request: HttpServletRequest,
) : HttpServletRequestWrapper(request) {
    private val head: ByteArray =
        if (request.contentLengthLong > MAX_BODY_BYTES) ByteArray(0) else request.inputStream.readNBytes(MAX_BODY_BYTES + 1)

    /** 버퍼링한 본문. 상한을 넘었으면 `null` */
    val body: ByteArray? = head.takeIf { request.contentLengthLong <= MAX_BODY_BYTES && it.size <= MAX_BODY_BYTES }

    override fun getInputStream(): ServletInputStream {
        val source =
            if (body !=
                null
            ) {
                ByteArrayInputStream(body)
            } else {
                SequenceInputStream(ByteArrayInputStream(head), super.getInputStream())
            }
        var finished = false
        return object : ServletInputStream() {
            override fun read(): Int = source.read().also { if (it == -1) finished = true }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int = source.read(b, off, len).also { if (it == -1) finished = true }

            override fun isFinished(): Boolean = finished

            override fun isReady(): Boolean = true

            override fun setReadListener(listener: ReadListener) = throw UnsupportedOperationException()
        }
    }

    override fun getReader(): BufferedReader {
        val charset = characterEncoding?.let(Charset::forName) ?: Charsets.UTF_8
        return BufferedReader(InputStreamReader(getInputStream(), charset))
    }

    companion object {
        /** 멱등 처리를 위해 버퍼링하는 본문의 상한. 멱등 키를 받는 엔드포인트의 본문은 이보다 훨씬 작다 */
        const val MAX_BODY_BYTES = 64 * 1024
    }
}
