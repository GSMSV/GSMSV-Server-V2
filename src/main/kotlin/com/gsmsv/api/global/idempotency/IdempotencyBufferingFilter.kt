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

/** 본문을 한 번에 읽어 두고, 몇 번이든 처음부터 다시 읽게 하는 요청 */
class CachedBodyRequest(
    request: HttpServletRequest,
) : HttpServletRequestWrapper(request) {
    val body: ByteArray = request.inputStream.readAllBytes()

    override fun getInputStream(): ServletInputStream {
        val source = ByteArrayInputStream(body)
        return object : ServletInputStream() {
            override fun read(): Int = source.read()

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int = source.read(b, off, len)

            override fun isFinished(): Boolean = source.available() == 0

            override fun isReady(): Boolean = true

            override fun setReadListener(listener: ReadListener) = throw UnsupportedOperationException()
        }
    }

    override fun getReader(): BufferedReader {
        val charset = characterEncoding?.let(Charset::forName) ?: Charsets.UTF_8
        return BufferedReader(InputStreamReader(getInputStream(), charset))
    }
}
