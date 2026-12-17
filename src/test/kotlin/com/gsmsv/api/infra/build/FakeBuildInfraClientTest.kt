package com.gsmsv.api.infra.build

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.job.FakeJobInfraClient
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FakeBuildInfraClientTest {
    private val jobs = FakeJobInfraClient()
    private val client = FakeBuildInfraClient(jobs)

    private val request =
        InfraBuildRequest(
            deploymentId = "deployment-8q4n6c3v",
            appId = "app-k3m9x2p7q4ta",
            serviceId = "service-6t2p8w4z",
            source = InfraBuildSourceGit(repo = "example-org/example-repo", ref = "0123456789abcdef0123456789abcdef01234567"),
        )

    @Test
    fun `빌드를 받으면 성공한 작업과 결과 이미지를 넣어 둔다`() {
        val accepted = client.createBuild(request, "op-build")

        val job = assertNotNull(jobs.getJob(accepted.jobId))
        assertEquals("build.run", job.type)
        assertEquals(request.deploymentId, job.resourceId)
        assertEquals("succeeded", job.status)
        val state = assertNotNull(client.getBuild(request.deploymentId))
        assertEquals("registry.example.com/app-k3m9x2p7q4ta/service-6t2p8w4z:deployment-8q4n6c3v", state.image)
        assertEquals(listOf(FakeBuildInfraClient.CreateCall(request, "op-build")), client.createCalls)
    }

    @Test
    fun `같은 멱등 키로 다시 부르면 처음 작업을 주고 키가 다르면 409다`() {
        val first = client.createBuild(request, "op-build")

        assertSame(first, client.createBuild(request, "op-build"))
        val e = assertFailsWith<BusinessException> { client.createBuild(request, "op-other") }
        assertEquals(ErrorCode.CONFLICT, e.errorCode)
    }

    @Test
    fun `같은 멱등 키에 요청이 다르면 Infra의 422처럼 GATEWAY_SYNC_FAILED로 실패한다`() {
        client.createBuild(request, "op-build")

        val e = assertFailsWith<BusinessException> { client.createBuild(request.copy(serviceId = "service-7u3q9x5a"), "op-build") }

        assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, e.errorCode)
        assertEquals(1, client.createCalls.size)
    }

    @Test
    fun `끝난 빌드의 로그는 끝까지 읽은 것으로 준다`() {
        assertNull(client.getBuildLogs(request.deploymentId))

        client.createBuild(request, "op-build")
        val page = assertNotNull(client.getBuildLogs(request.deploymentId))

        assertTrue(page.complete)
        assertTrue(page.lines.isNotEmpty())
    }

    @Test
    fun `기록을 잃으면 빌드 상태가 null이다`() {
        client.createBuild(request, "op-build")

        client.remove(request.deploymentId)

        assertNull(client.getBuild(request.deploymentId))
    }
}
