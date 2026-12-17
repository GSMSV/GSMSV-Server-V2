package com.gsmsv.api.infra.vm

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HttpVmMetricsInfraClientTest {
    private val builder =
        RestClient
            .builder()
            .baseUrl("http://go.test")
            .defaultHeader("X-Internal-Secret", "test-secret")
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = HttpVmMetricsInfraClient(builder.build())

    @Test
    fun `기간을 소문자 쿼리로 보내고 점을 오래된 것부터 그대로 옮긴다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=day"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-Internal-Secret", "test-secret"))
            .andRespond(
                withSuccess(
                    """
                    {"period":"day","points":[
                      {"at":"2026-12-14T09:00:00Z","cpu_percent":3.1,"memory_mb":812.5,"net_in_bps":1024.0,
                       "net_out_bps":512.0,"disk_read_bps":0.0,"disk_write_bps":4096.0},
                      {"at":"2026-12-14T09:30:00Z","cpu_percent":7.25,"memory_mb":900,"net_in_bps":2048,
                       "net_out_bps":256,"disk_read_bps":128,"disk_write_bps":64}
                    ]}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val samples = client.getMetrics(VM_ID, VmMetricsPeriod.DAY)

        assertEquals(
            listOf(
                VmMetricSample(Instant.parse("2026-12-14T09:00:00Z"), 3.1, 812.5, 1024.0, 512.0, 0.0, 4096.0),
                VmMetricSample(Instant.parse("2026-12-14T09:30:00Z"), 7.25, 900.0, 2048.0, 256.0, 128.0, 64.0),
            ),
            samples,
        )
        server.verify()
    }

    @Test
    fun `측정값이 없는 칸은 0으로 채우지 않고 null로 둔다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(
                withSuccess(
                    """
                    {"period":"hour","points":[
                      {"at":"2026-12-14T09:00:00Z","cpu_percent":3.1,"memory_mb":null,"net_in_bps":null,
                       "net_out_bps":null,"disk_read_bps":null,"disk_write_bps":null}
                    ]}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val samples = client.getMetrics(VM_ID, VmMetricsPeriod.HOUR)

        assertEquals(
            listOf(VmMetricSample(Instant.parse("2026-12-14T09:00:00Z"), 3.1, null, null, null, null, null)),
            samples,
        )
    }

    @Test
    fun `기록이 아직 없으면 빈 목록이다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(withSuccess("""{"period":"hour","points":[]}""", MediaType.APPLICATION_JSON))

        assertTrue(client.getMetrics(VM_ID, VmMetricsPeriod.HOUR).isEmpty())
    }

    @Test
    fun `VM이 Infra에 없어 404면 빈 목록이다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(
                withStatus(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""{"code":"RESOURCE_NOT_FOUND","retryable":false,"request_id":"r"}"""),
            )

        assertTrue(client.getMetrics(VM_ID, VmMetricsPeriod.HOUR).isEmpty())
    }

    @Test
    fun `Go가 503을 주면 503 UPSTREAM_UNAVAILABLE로 바꾼다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))

        val e = assertFailsWith<BusinessException> { client.getMetrics(VM_ID, VmMetricsPeriod.HOUR) }

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `points가 null이면 빈 목록이다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(withSuccess("""{"period":"hour","points":null}""", MediaType.APPLICATION_JSON))

        assertTrue(client.getMetrics(VM_ID, VmMetricsPeriod.HOUR).isEmpty())
    }

    @Test
    fun `Go가 500을 주면 503 UPSTREAM_UNAVAILABLE로 바꾼다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        val e = assertFailsWith<BusinessException> { client.getMetrics(VM_ID, VmMetricsPeriod.HOUR) }

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `Go가 409를 주면 503 UPSTREAM_UNAVAILABLE로 바꾼다`() {
        server
            .expect(requestTo("http://go.test/vms/$VM_ID/metrics?period=hour"))
            .andRespond(
                withStatus(HttpStatus.CONFLICT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""{"code":"INVALID_STATE","retryable":false,"request_id":"r"}"""),
            )

        val e = assertFailsWith<BusinessException> { client.getMetrics(VM_ID, VmMetricsPeriod.HOUR) }

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, e.errorCode)
    }

    private companion object {
        const val VM_ID = "vm-k3m9x2p7q4ta"
    }
}
