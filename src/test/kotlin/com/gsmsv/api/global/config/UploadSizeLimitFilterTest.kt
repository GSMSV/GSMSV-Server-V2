package com.gsmsv.api.global.config

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.util.unit.DataSize
import tools.jackson.databind.json.JsonMapper
import java.util.stream.Stream

class UploadSizeLimitFilterTest {
    private val limit = UploadSizeLimit(HttpMethod.POST, Regex("^/upload$"), DataSize.ofBytes(100))
    private val provider =
        mockk<ObjectProvider<UploadSizeLimit>> { every { orderedStream() } answers { Stream.of(limit) } }
    private val filter = UploadSizeLimitFilter(provider, JsonMapper())

    @Test
    fun `Content-Length가 한도를 넘으면 본문을 받지 않고 413 PAYLOAD_TOO_LARGE로 끝낸다`() {
        val request = request("POST", "/upload", limit.maxRequestBytes + 1)
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(request, response, chain)

        assertEquals(413, response.status)
        assertTrue(response.contentAsString.contains("\"code\":\"PAYLOAD_TOO_LARGE\""))
        assertEquals("close", response.getHeader("Connection"))
        assertNull(chain.request)
    }

    @Test
    fun `한도 이하면 다음 필터로 넘긴다`() {
        val chain = MockFilterChain()

        filter.doFilter(request("POST", "/upload", limit.maxRequestBytes), MockHttpServletResponse(), chain)

        assertNotNull(chain.request)
    }

    @Test
    fun `Content-Length가 없으면 multipart 한도에 맡긴다`() {
        val chain = MockFilterChain()

        filter.doFilter(request("POST", "/upload", null), MockHttpServletResponse(), chain)

        assertNotNull(chain.request)
    }

    @Test
    fun `등록하지 않은 경로·메서드는 검사하지 않는다`() {
        for ((method, path) in listOf("POST" to "/other", "PUT" to "/upload")) {
            val chain = MockFilterChain()

            filter.doFilter(request(method, path, limit.maxRequestBytes + 1), MockHttpServletResponse(), chain)

            assertNotNull(chain.request)
        }
    }

    private fun request(
        method: String,
        path: String,
        contentLength: Long?,
    ) = MockHttpServletRequest(method, path).apply {
        // MockHttpServletRequest는 Content-Length를 본문 길이로 정한다. null이면 본문을 두지 않아 -1이다
        contentLength?.let { setContent(ByteArray(it.toInt())) }
    }
}
