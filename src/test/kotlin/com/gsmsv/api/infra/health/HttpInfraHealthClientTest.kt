package com.gsmsv.api.infra.health

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HttpInfraHealthClientTest {
    private val builder = RestClient.builder().baseUrl("http://go.test")
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = HttpInfraHealthClient(builder.build())

    @Test
    fun `healthz의 boot_id를 돌려준다`() {
        server
            .expect(requestTo("http://go.test/healthz"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("""{"status":"up","boot_id":"boot-k3m9x2p7q4ta"}""", MediaType.APPLICATION_JSON))

        assertEquals("boot-k3m9x2p7q4ta", client.bootId())
    }

    @Test
    fun `boot_id가 없거나 Infra가 응답하지 못하면 실패다`() {
        server
            .expect(requestTo("http://go.test/healthz"))
            .andRespond(withSuccess("""{"status":"up"}""", MediaType.APPLICATION_JSON))
        server.expect(requestTo("http://go.test/healthz")).andRespond(withServiceUnavailable())

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, assertFailsWith<BusinessException> { client.bootId() }.errorCode)
        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, assertFailsWith<BusinessException> { client.bootId() }.errorCode)
    }
}
