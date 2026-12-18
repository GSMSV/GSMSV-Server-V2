package com.gsmsv.api.infra.build

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.job.InfraJobAccepted
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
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

class HttpBuildInfraClientTest {
    private val builder = RestClient.builder().baseUrl("http://go.test")
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = HttpBuildInfraClient(builder.build())

    private val gitRequest =
        InfraBuildRequest(
            deploymentId = DEPLOYMENT_ID,
            appId = APP_ID,
            serviceId = SERVICE_ID,
            source = InfraBuildSourceGit(repo = "example-org/example-repo", ref = COMMIT, subdir = "web", accessToken = ACCESS_TOKEN),
            env = listOf(InfraBuildEnvVar("VITE_API_URL", ENV_VALUE)),
        )

    private val archiveRequest =
        gitRequest.copy(source = InfraBuildSourceArchive(url = ARCHIVE_URL, sha256 = SHA256), env = emptyList())

    @Test
    fun `빌드 시작은 멱등 키와 함께 git 소스를 type 판별자로 보낸다`() {
        server
            .expect(requestTo("http://go.test/builds"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Idempotency-Key", OPERATION_ID))
            .andExpect(
                content().json(
                    """
                    {"deployment_id":"$DEPLOYMENT_ID","app_id":"$APP_ID","service_id":"$SERVICE_ID",
                     "source":{"type":"git","repo":"example-org/example-repo","ref":"$COMMIT","subdir":"web","access_token":"$ACCESS_TOKEN"},
                     "env":[{"name":"VITE_API_URL","value":"$ENV_VALUE"}]}
                    """.trimIndent(),
                    true,
                ),
            ).andRespond(accepted("job-4n7c2x9m5q8t"))

        val result = client.createBuild(gitRequest, OPERATION_ID)

        assertEquals(InfraJobAccepted("job-4n7c2x9m5q8t", "queued", 0), result)
        server.verify()
    }

    @Test
    fun `압축 파일 소스는 url과 sha256을 보낸다`() {
        server
            .expect(requestTo("http://go.test/builds"))
            .andExpect(
                content().json(
                    """
                    {"deployment_id":"$DEPLOYMENT_ID","app_id":"$APP_ID","service_id":"$SERVICE_ID",
                     "source":{"type":"archive","url":"$ARCHIVE_URL","sha256":"$SHA256"},"env":[]}
                    """.trimIndent(),
                    true,
                ),
            ).andRespond(accepted("job-4n7c2x9m5q8t"))

        client.createBuild(archiveRequest, OPERATION_ID)

        server.verify()
    }

    @Test
    fun `같은 배포 기록으로 끝나지 않은 작업이 있어 Go가 409를 주면 409 CONFLICT로 바꾼다`() {
        server
            .expect(requestTo("http://go.test/builds"))
            .andRespond(withStatus(HttpStatus.CONFLICT))

        val e = assertFailsWith<BusinessException> { client.createBuild(gitRequest, OPERATION_ID) }

        assertEquals(ErrorCode.CONFLICT, e.errorCode)
    }

    @Test
    fun `빌드 상태와 결과 이미지를 읽는다`() {
        server
            .expect(requestTo("http://go.test/builds/$DEPLOYMENT_ID"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """
                    {"deployment_id":"$DEPLOYMENT_ID","status":"succeeded","stage":"pushing","builder":"dockerfile",
                     "image":"registry.example.com/$APP_ID/$SERVICE_ID:$DEPLOYMENT_ID",
                     "started_at":"2026-12-14T09:00:05Z","finished_at":"2026-12-14T09:03:40Z","extra":"무시"}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val state = client.getBuild(DEPLOYMENT_ID)

        assertEquals(
            InfraBuildState(
                deploymentId = DEPLOYMENT_ID,
                status = "succeeded",
                stage = "pushing",
                builder = "dockerfile",
                image = "registry.example.com/$APP_ID/$SERVICE_ID:$DEPLOYMENT_ID",
                startedAt = Instant.parse("2026-12-14T09:00:05Z"),
                finishedAt = Instant.parse("2026-12-14T09:03:40Z"),
            ),
            state,
        )
    }

    @Test
    fun `빌드 기록이 없으면 null을 돌려준다`() {
        server.expect(requestTo("http://go.test/builds/$DEPLOYMENT_ID")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(client.getBuild(DEPLOYMENT_ID))
    }

    @Test
    fun `빌드 로그는 커서와 줄 수를 쿼리로 싣는다`() {
        server
            .expect(requestTo("http://go.test/builds/$DEPLOYMENT_ID/logs?cursor=c-20&limit=100"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """
                    {"lines":[{"at":"2026-12-14T09:01:12Z","text":"Step 1/5 : FROM node:22-alpine"}],"next_cursor":"c-21","complete":true}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val page = client.getBuildLogs(DEPLOYMENT_ID, cursor = "c-20", limit = 100)

        assertEquals(
            InfraLogPage(
                lines = listOf(InfraLogLine(Instant.parse("2026-12-14T09:01:12Z"), "Step 1/5 : FROM node:22-alpine")),
                nextCursor = "c-21",
                complete = true,
            ),
            page,
        )
    }

    @Test
    fun `커서가 없으면 쿼리 없이 처음부터 읽는다`() {
        server
            .expect(requestTo("http://go.test/builds/$DEPLOYMENT_ID/logs"))
            .andRespond(withSuccess("""{"lines":[],"next_cursor":"c-0","complete":false}""", MediaType.APPLICATION_JSON))

        val page = client.getBuildLogs(DEPLOYMENT_ID)

        assertEquals(InfraLogPage(emptyList(), "c-0", false), page)
        server.verify()
    }

    @Test
    fun `요청의 toString에 접근 토큰·압축 파일 주소·변수 값이 나오지 않는다`() {
        val texts = listOf(gitRequest.toString(), archiveRequest.toString())

        texts.forEach { text ->
            assertFalse(text.contains(ACCESS_TOKEN), text)
            assertFalse(text.contains(ARCHIVE_URL), text)
            assertFalse(text.contains(ENV_VALUE), text)
        }
        assertTrue(gitRequest.toString().contains("VITE_API_URL"))
    }

    @Test
    fun `빌드 요청이 실패해도 로그에 비밀값이 남지 않는다`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(appender)
        try {
            server.expect(requestTo("http://go.test/builds")).andRespond(withStatus(HttpStatus.BAD_REQUEST))
            server.expect(requestTo("http://go.test/builds")).andRespond(withStatus(HttpStatus.BAD_REQUEST))

            assertFailsWith<BusinessException> { client.createBuild(gitRequest, OPERATION_ID) }
            assertFailsWith<BusinessException> { client.createBuild(archiveRequest, OPERATION_ID) }
        } finally {
            root.detachAppender(appender)
        }

        assertTrue(appender.list.isNotEmpty())
        appender.list.map { it.formattedMessage }.forEach { message ->
            assertFalse(message.contains(ACCESS_TOKEN), message)
            assertFalse(message.contains(ARCHIVE_URL), message)
            assertFalse(message.contains(ENV_VALUE), message)
        }
    }

    private fun accepted(jobId: String) =
        withStatus(HttpStatus.ACCEPTED)
            .contentType(MediaType.APPLICATION_JSON)
            .body("""{"job_id":"$jobId","status":"queued","queue_position":0}""")

    private companion object {
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
        const val DEPLOYMENT_ID = "deployment-8q4n6c3v"
        const val APP_ID = "app-k3m9x2p7q4ta"
        const val SERVICE_ID = "service-6t2p8w4z"
        const val COMMIT = "0123456789abcdef0123456789abcdef01234567"
        const val SHA256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val ACCESS_TOKEN = "example-not-a-real-token"
        const val ARCHIVE_URL = "https://uploads.example.com/archive-not-a-real-signature"
        const val ENV_VALUE = "https://api.example.com/not-a-real-value"
    }
}
