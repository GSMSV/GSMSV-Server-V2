package com.gsmsv.api.infra.app

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.build.InfraLogLine
import com.gsmsv.api.infra.build.InfraLogPage
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.VmMetricSample
import com.gsmsv.api.infra.vm.VmMetricsPeriod
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.ExpectedCount
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpAppRuntimeInfraClientTest {
    private val builder = RestClient.builder().baseUrl("http://go.test")
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = HttpAppRuntimeInfraClient(builder.build())

    private val service = InfraServiceRef(APP_ID, ENV_ID, SERVICE_ID)
    private val serviceUrl = "http://go.test/apps/$APP_ID/envs/$ENV_ID/services/$SERVICE_ID"

    private val request =
        InfraServiceDeployRequest(
            image = "registry.example.com/$APP_ID/$SERVICE_ID:deployment-8q4n6c3v",
            registryAuth = InfraRegistryAuth(REGISTRY_USER, REGISTRY_PASSWORD),
            kind = InfraServiceKind.WEB,
            port = 3000,
            command = null,
            healthCheckPath = "/healthz",
            vcpu = 0.5,
            memoryMb = 512,
            env =
                listOf(
                    InfraServiceEnvVar("NODE_ENV", PLAIN_VALUE, secret = false),
                    InfraServiceEnvVar("DATABASE_PASSWORD", SECRET_VALUE, secret = true),
                ),
            preDeploy = InfraPreDeploy(listOf("npm", "run", "migrate"), 600),
        )

    @Test
    fun `서비스 배포는 멱등 키와 함께 PUT으로 보낸다`() {
        server
            .expect(requestTo(serviceUrl))
            .andExpect(method(HttpMethod.PUT))
            .andExpect(header("Idempotency-Key", OPERATION_ID))
            .andExpect(
                content().json(
                    """
                    {"image":"registry.example.com/$APP_ID/$SERVICE_ID:deployment-8q4n6c3v",
                     "registry_auth":{"username":"$REGISTRY_USER","password":"$REGISTRY_PASSWORD"},
                     "kind":"web","port":3000,"command":null,"health_check_path":"/healthz","vcpu":0.5,"memory_mb":512,
                     "env":[{"name":"NODE_ENV","value":"$PLAIN_VALUE","secret":false},
                            {"name":"DATABASE_PASSWORD","value":"$SECRET_VALUE","secret":true}],
                     "pre_deploy":{"command":["npm","run","migrate"],"timeout_sec":600}}
                    """.trimIndent(),
                    true,
                ),
            ).andRespond(accepted("job-7k3m9q2w5x8n"))

        val result = client.deployService(service, request, OPERATION_ID)

        assertEquals(InfraJobAccepted("job-7k3m9q2w5x8n", "queued", 0), result)
        server.verify()
    }

    @Test
    fun `서비스에 끝나지 않은 작업이 있어 Go가 409를 주면 409 CONFLICT로 바꾼다`() {
        server.expect(requestTo(serviceUrl)).andRespond(withStatus(HttpStatus.CONFLICT))

        val e = assertFailsWith<BusinessException> { client.deployService(service, request, OPERATION_ID) }

        assertEquals(ErrorCode.CONFLICT, e.errorCode)
    }

    @Test
    fun `서비스 실제 상태를 읽는다`() {
        server
            .expect(requestTo(serviceUrl))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """
                    {"service_id":"$SERVICE_ID","env_id":"$ENV_ID","applied_key":"$OPERATION_ID","image":"img:1","phase":"running",
                     "ready":true,"restarts":2,"started_at":null,"observed_at":"2026-12-14T09:10:00Z","extra":"무시"}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(
            InfraServiceState(SERVICE_ID, ENV_ID, OPERATION_ID, "img:1", "running", true, 2, null, Instant.parse("2026-12-14T09:10:00Z")),
            client.getService(service),
        )
    }

    @Test
    fun `서비스가 없으면 상태·로그·사용량이 null이다`() {
        server.expect(requestTo(serviceUrl)).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$serviceUrl/logs")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("$serviceUrl/metrics?period=hour")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(client.getService(service))
        assertNull(client.getServiceLogs(service))
        assertNull(client.getServiceMetrics(service, VmMetricsPeriod.HOUR))
        server.verify()
    }

    @Test
    fun `재시작은 본문 없이 멱등 키와 함께 POST로 보낸다`() {
        server
            .expect(requestTo("$serviceUrl/restart"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Idempotency-Key", OPERATION_ID))
            .andExpect(content().string(""))
            .andRespond(accepted("job-5q8m2x7n4w9k"))

        assertEquals("job-5q8m2x7n4w9k", client.restartService(service, OPERATION_ID)?.jobId)
        server.verify()
    }

    @Test
    fun `재시작할 서비스가 없어 Go가 404를 주면 null이다`() {
        server.expect(requestTo("$serviceUrl/restart")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(client.restartService(service, OPERATION_ID))
        server.verify()
    }

    @Test
    fun `서비스·환경·앱 지우기는 멱등 키와 함께 DELETE로 보낸다`() {
        listOf(serviceUrl, "http://go.test/apps/$APP_ID/envs/$ENV_ID", "http://go.test/apps/$APP_ID").forEach { url ->
            server
                .expect(ExpectedCount.once(), requestTo(url))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(header("Idempotency-Key", OPERATION_ID))
                .andRespond(accepted("job-3w9x4n7q2m6k"))
        }

        client.deleteService(service, OPERATION_ID)
        client.deleteEnvironment(APP_ID, ENV_ID, OPERATION_ID)
        client.deleteApp(APP_ID, OPERATION_ID)

        server.verify()
    }

    @Test
    fun `지우기에 Go가 404를 주면 계약 밖 응답이라 실패로 바꾼다`() {
        server.expect(requestTo("http://go.test/apps/$APP_ID")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        val e = assertFailsWith<BusinessException> { client.deleteApp(APP_ID, OPERATION_ID) }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, e.errorCode)
    }

    @Test
    fun `실행 로그는 커서와 줄 수를 쿼리로 싣는다`() {
        server
            .expect(requestTo("$serviceUrl/logs?cursor=c-318&limit=50"))
            .andRespond(
                withSuccess(
                    """{"lines":[{"at":"2026-12-14T09:10:01Z","text":"server listening on 3000"}],"next_cursor":"c-319","complete":false}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(
            InfraLogPage(listOf(InfraLogLine(Instant.parse("2026-12-14T09:10:01Z"), "server listening on 3000")), "c-319", false),
            client.getServiceLogs(service, cursor = "c-318", limit = 50),
        )
    }

    @Test
    fun `사용량은 기간을 쿼리로 싣고 VmMetricSample로 옮긴다`() {
        server
            .expect(requestTo("$serviceUrl/metrics?period=day"))
            .andRespond(
                withSuccess(
                    """
                    {"period":"day","points":[{"at":"2026-12-14T09:30:00Z","cpu_percent":12.5,"memory_mb":214,
                     "net_in_bps":null,"net_out_bps":null,"disk_read_bps":null,"disk_write_bps":null}]}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(
            listOf(VmMetricSample(Instant.parse("2026-12-14T09:30:00Z"), 12.5, 214.0, null, null, null, null)),
            client.getServiceMetrics(service, VmMetricsPeriod.DAY),
        )
    }

    @Test
    fun `배포 요청의 toString에 레지스트리 로그인과 변수 값이 나오지 않는다`() {
        val text = request.toString()

        listOf(REGISTRY_USER, REGISTRY_PASSWORD, PLAIN_VALUE, SECRET_VALUE).forEach { assertFalse(text.contains(it), text) }
        assertTrue(text.contains("DATABASE_PASSWORD"))
    }

    @Test
    fun `배포 요청이 실패해도 로그에 비밀값이 남지 않는다`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(appender)
        try {
            server.expect(requestTo(serviceUrl)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY))

            assertFailsWith<BusinessException> { client.deployService(service, request, OPERATION_ID) }
        } finally {
            root.detachAppender(appender)
        }

        assertTrue(appender.list.isNotEmpty())
        appender.list.map { it.formattedMessage }.forEach { message ->
            listOf(REGISTRY_PASSWORD, PLAIN_VALUE, SECRET_VALUE).forEach { assertFalse(message.contains(it), message) }
        }
    }

    private fun accepted(jobId: String) =
        withStatus(HttpStatus.ACCEPTED)
            .contentType(MediaType.APPLICATION_JSON)
            .body("""{"job_id":"$jobId","status":"queued","queue_position":0}""")

    private companion object {
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val APP_ID = "app-k3m9x2p7q4ta"
        const val ENV_ID = "env-2k9m5x7q"
        const val SERVICE_ID = "service-6t2p8w4z"
        const val REGISTRY_USER = "example-registry-user"
        const val REGISTRY_PASSWORD = "example-not-a-real-password"
        const val PLAIN_VALUE = "example-plain-value"
        const val SECRET_VALUE = "example-not-a-real-secret"
    }
}
