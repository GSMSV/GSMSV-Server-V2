package com.gsmsv.api.global.config

import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.ErrorResponse
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.unit.DataSize
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.json.JsonMapper

/**
 * 파일 업로드 API 하나의 요청 본문 한도. [maxFileSize]에 multipart 머리글 몫으로 [OVERHEAD]를 더해 본문 한도로 쓴다.
 * 본문이 이 값을 넘으면 파일도 한도를 넘었다고 볼 수 있다.
 */
data class UploadSizeLimit(
    val method: HttpMethod,
    val path: Regex,
    val maxFileSize: DataSize,
) {
    val maxRequestBytes: Long
        get() = maxFileSize.toBytes() + OVERHEAD.toBytes()

    fun matches(request: HttpServletRequest): Boolean =
        request.method == method.name() && path.matches(request.requestURI.removePrefix(request.contextPath))

    companion object {
        val OVERHEAD: DataSize = DataSize.ofMegabytes(1)
    }
}

/**
 * 업로드 API는 `Content-Length`만 보고 한도를 넘는 요청을 본문을 받기 전에 413으로 끊는다.
 *
 * `spring.servlet.multipart`의 한도는 모든 API에 같은 값이라 가장 큰 업로드(압축 파일 배포)에 맞춰 두었다.
 * 그보다 작은 업로드도 큰 파일을 디스크에 다 받은 뒤에야 거절되지 않도록 API마다 여기서 먼저 막는다.
 * `Content-Length`가 없는 요청(chunked)은 multipart 한도와 각 서비스의 크기 검사가 막는다.
 * 인증보다 먼저 돌아 인증하지 않은 요청의 큰 본문도 받지 않는다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class UploadSizeLimitFilter(
    limitProvider: ObjectProvider<UploadSizeLimit>,
    private val jsonMapper: JsonMapper,
) : OncePerRequestFilter() {
    // 한도를 하나도 등록하지 않은 구성(테스트 슬라이스 등)에서도 빈을 만들 수 있게 ObjectProvider로 받는다
    private val limits: List<UploadSizeLimit> by lazy { limitProvider.orderedStream().toList() }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val length = request.contentLengthLong
        val limit = limits.firstOrNull { it.matches(request) }
        if (limit == null || length < 0 || length <= limit.maxRequestBytes) {
            filterChain.doFilter(request, response)
            return
        }
        val requestId = request.getAttribute(RequestIdFilter.ATTRIBUTE) as? String ?: RequestIdFilter.generate()
        val errorCode = ErrorCode.PAYLOAD_TOO_LARGE
        response.status = errorCode.status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        // 남은 본문을 읽지 않고 연결을 닫게 한다
        response.setHeader("Connection", "close")
        jsonMapper.writeValue(response.outputStream, ErrorResponse(errorCode.name, errorCode.message, requestId))
    }
}
