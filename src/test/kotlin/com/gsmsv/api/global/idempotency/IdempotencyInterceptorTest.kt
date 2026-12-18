package com.gsmsv.api.global.idempotency

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.method.HandlerMethod
import org.springframework.web.util.ContentCachingResponseWrapper
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdempotencyInterceptorTest {
    private val service = mockk<IdempotencyService>(relaxed = true)
    private val interceptor = IdempotencyInterceptor(service)

    private class Handlers {
        @Idempotent
        fun idempotent() = Unit

        fun plain() = Unit
    }

    private val idempotentHandler = HandlerMethod(Handlers(), Handlers::class.java.getMethod("idempotent"))
    private val plainHandler = HandlerMethod(Handlers(), Handlers::class.java.getMethod("plain"))

    @BeforeEach
    fun login() {
        val user = AuthenticatedUser("user-0123456789ab", Role.USER)
        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken(user, null, emptyList())
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    private fun request(
        key: String? = "key-1",
        body: String = """{"name":"앱"}""",
        path: String = "/api/v2/apps",
    ): CachedBodyRequest {
        val raw =
            MockHttpServletRequest("POST", path).apply {
                setContent(body.toByteArray())
                key?.let { addHeader(IdempotencyInterceptor.HEADER, it) }
            }
        return CachedBodyRequest(raw)
    }

    @Test
    fun `처음 온 요청은 키를 점유하고 처리한다`() {
        every { service.claim(any(), any(), any()) } returns ClaimResult.Claimed("token", "hash")

        assertTrue(interceptor.preHandle(request(), MockHttpServletResponse(), idempotentHandler))
        verify { service.claim("user-0123456789ab", "key-1", any()) }
    }

    @Test
    fun `Idempotent가 없는 엔드포인트는 키를 보지 않는다`() {
        assertTrue(interceptor.preHandle(request(), MockHttpServletResponse(), plainHandler))
        verify(exactly = 0) { service.claim(any(), any(), any()) }
    }

    @Test
    fun `키가 없으면 그냥 처리한다`() {
        assertTrue(interceptor.preHandle(request(key = null), MockHttpServletResponse(), idempotentHandler))
        verify(exactly = 0) { service.claim(any(), any(), any()) }
    }

    @Test
    fun `키 형식이 틀리면 INVALID_REQUEST다`() {
        val error =
            assertThrows<BusinessException> {
                interceptor.preHandle(request(key = "키".repeat(3)), MockHttpServletResponse(), idempotentHandler)
            }

        assertEquals(ErrorCode.INVALID_REQUEST, error.errorCode)
    }

    @Test
    fun `같은 요청을 처리했으면 처음 응답을 그대로 돌려준다`() {
        val stored = StoredResponse(201, "application/json", "/api/v2/apps/x", """{"id":"app-1"}""".toByteArray())
        every { service.claim(any(), any(), any()) } returns ClaimResult.Replay(stored)
        val response = MockHttpServletResponse()

        assertFalse(interceptor.preHandle(request(), response, idempotentHandler))
        assertEquals(201, response.status)
        assertEquals("application/json", response.contentType)
        assertEquals("/api/v2/apps/x", response.getHeader("Location"))
        assertEquals("""{"id":"app-1"}""", response.contentAsString)
    }

    @Test
    fun `같은 키에 다른 요청이면 IDEMPOTENCY_KEY_REUSED다`() {
        every { service.claim(any(), any(), any()) } returns ClaimResult.Mismatch

        val error = assertThrows<BusinessException> { interceptor.preHandle(request(), MockHttpServletResponse(), idempotentHandler) }

        assertEquals(ErrorCode.IDEMPOTENCY_KEY_REUSED, error.errorCode)
        assertEquals(422, error.errorCode.status.value())
    }

    @Test
    fun `같은 요청이 처리 중이면 CONFLICT다`() {
        every { service.claim(any(), any(), any()) } returns ClaimResult.InProgress

        val error = assertThrows<BusinessException> { interceptor.preHandle(request(), MockHttpServletResponse(), idempotentHandler) }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
    }

    @Test
    fun `2xx로 끝나면 응답을 저장한다`() {
        val claim = ClaimResult.Claimed("token", "hash")
        every { service.claim(any(), any(), any()) } returns claim
        val request = request()
        val response = ContentCachingResponseWrapper(MockHttpServletResponse())
        interceptor.preHandle(request, response, idempotentHandler)
        response.status = 201
        response.contentType = "application/json"
        response.outputStream.write("""{"id":"app-1"}""".toByteArray())

        interceptor.afterCompletion(request, response, idempotentHandler, null)

        val stored = slot<StoredResponse>()
        verify { service.complete("user-0123456789ab", "key-1", claim, capture(stored)) }
        assertEquals(201, stored.captured.status)
        assertEquals("""{"id":"app-1"}""", String(stored.captured.body))
    }

    @Test
    fun `오류로 끝나면 응답을 저장하지 않고 점유를 푼다`() {
        val claim = ClaimResult.Claimed("token", "hash")
        every { service.claim(any(), any(), any()) } returns claim
        val request = request()
        val response = ContentCachingResponseWrapper(MockHttpServletResponse())
        interceptor.preHandle(request, response, idempotentHandler)
        response.status = 409

        interceptor.afterCompletion(request, response, idempotentHandler, null)

        verify { service.release("user-0123456789ab", "key-1", claim) }
        verify(exactly = 0) { service.complete(any(), any(), any(), any()) }
    }

    @Test
    fun `본문이나 경로가 다르면 요청 해시가 다르다`() {
        val base = IdempotencyInterceptor.requestHash(request(), request().body!!)

        assertEquals(base, IdempotencyInterceptor.requestHash(request(), request().body!!))
        assertNotEquals(base, IdempotencyInterceptor.requestHash(request(), request(body = """{"name":"다른 앱"}""").body!!))
        val otherPath = request(path = "/api/v2/teams/team-1/apps")
        assertNotEquals(base, IdempotencyInterceptor.requestHash(otherPath, otherPath.body!!))
    }

    @Test
    fun `본문이 상한을 넘으면 INVALID_REQUEST로 거절하고 키를 점유하지 않는다`() {
        val big = "a".repeat(CachedBodyRequest.MAX_BODY_BYTES + 1)

        val error =
            assertThrows<BusinessException> {
                interceptor.preHandle(request(body = big), MockHttpServletResponse(), idempotentHandler)
            }

        assertEquals(ErrorCode.INVALID_REQUEST, error.errorCode)
        verify(exactly = 0) { service.claim(any(), any(), any()) }
    }

    @Test
    fun `상한을 넘는 본문은 버퍼링하지 않고 원래 본문을 그대로 넘긴다`() {
        val big = "a".repeat(CachedBodyRequest.MAX_BODY_BYTES + 10)
        val request = request(body = big)

        assertNull(request.body)
        assertEquals(big, String(request.inputStream.readAllBytes()))
    }

    @Test
    fun `버퍼링한 요청 본문은 여러 번 읽을 수 있다`() {
        val request = request()

        assertEquals("""{"name":"앱"}""", String(request.inputStream.readAllBytes()))
        assertEquals("""{"name":"앱"}""", request.reader.readText())
    }
}
