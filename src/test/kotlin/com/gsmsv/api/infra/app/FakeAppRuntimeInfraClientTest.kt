package com.gsmsv.api.infra.app

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.job.FakeJobInfraClient
import com.gsmsv.api.infra.vm.VmMetricsPeriod
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class FakeAppRuntimeInfraClientTest {
    private val jobs = FakeJobInfraClient()
    private val client = FakeAppRuntimeInfraClient(jobs)

    private val web = InfraServiceRef("app-k3m9x2p7q4ta", "env-2k9m5x7q", "service-6t2p8w4z")
    private val worker = web.copy(serviceId = "service-7u3q9x5a")
    private val otherEnv = web.copy(envId = "env-3m5n7p9q")

    private val request =
        InfraServiceDeployRequest(
            image = "registry.example.com/app-k3m9x2p7q4ta/service-6t2p8w4z:deployment-8q4n6c3v",
            kind = InfraServiceKind.WEB,
            port = 3000,
            vcpu = 0.5,
            memoryMb = 512,
        )

    @Test
    fun `배포하면 칸이 running이고 applied_key가 멱등 키이며 끝난 작업을 넣어 둔다`() {
        val accepted = client.deployService(web, request, "op-deploy")

        val state = assertNotNull(client.getService(web))
        assertEquals("op-deploy", state.appliedKey)
        assertEquals("running", state.phase)
        assertEquals(request.image, state.image)
        val job = assertNotNull(jobs.getJob(accepted.jobId))
        assertEquals("service.deploy", job.type)
        assertEquals(web.serviceId, job.resourceId)
        assertEquals("succeeded", job.status)
    }

    @Test
    fun `같은 멱등 키로 같은 요청을 다시 부르면 처음 작업을 준다`() {
        val first = client.deployService(web, request, "op-deploy")
        val again = client.deployService(web, request, "op-deploy")

        assertSame(first, again)
        assertEquals(1, client.deployCalls.size)
    }

    @Test
    fun `같은 멱등 키에 요청이 다르면 Infra의 422처럼 GATEWAY_SYNC_FAILED로 실패한다`() {
        client.deployService(web, request, "op-deploy")
        client.deleteService(worker, "op-delete")

        val changedBody = assertFailsWith<BusinessException> { client.deployService(web, request.copy(image = "img:2"), "op-deploy") }
        val otherTarget = assertFailsWith<BusinessException> { client.deleteService(web, "op-delete") }
        val otherCommand = assertFailsWith<BusinessException> { client.restartService(worker, "op-delete") }

        listOf(changedBody, otherTarget, otherCommand).forEach { assertEquals(ErrorCode.GATEWAY_SYNC_FAILED, it.errorCode) }
        assertEquals(1, client.deployCalls.size)
        assertEquals(request.image, client.getService(web)?.image)
    }

    @Test
    fun `없는 칸을 재시작하면 null이고 있으면 끝난 작업을 준다`() {
        assertNull(client.restartService(web, "op-restart-1"))
        assertEquals(0, client.restartCalls.size)

        client.deployService(web, request, "op-deploy")
        val accepted = assertNotNull(client.restartService(web, "op-restart-2"))

        assertEquals("service.restart", jobs.getJob(accepted.jobId)?.type)
    }

    @Test
    fun `지우기는 이미 없어도 작업을 받는다`() {
        client.deployService(web, request, "op-deploy")

        client.deleteService(web, "op-delete-1")
        val again = client.deleteService(web, "op-delete-2")

        assertNull(client.getService(web))
        assertEquals("succeeded", jobs.getJob(again.jobId)?.status)
    }

    @Test
    fun `환경 지우기는 그 환경의 칸만, 앱 지우기는 앱의 모든 칸을 지운다`() {
        client.deployService(web, request, "op-1")
        client.deployService(worker, request, "op-2")
        client.deployService(otherEnv, request, "op-3")

        val envJob = client.deleteEnvironment(web.appId, web.envId, "op-env")

        assertNull(client.getService(web))
        assertNull(client.getService(worker))
        assertNotNull(client.getService(otherEnv))
        assertEquals("env.delete", jobs.getJob(envJob.jobId)?.type)

        val appJob = client.deleteApp(web.appId, "op-app")

        assertNull(client.getService(otherEnv))
        assertEquals("app.delete", jobs.getJob(appJob.jobId)?.type)
    }

    @Test
    fun `로그와 사용량은 칸이 있을 때만 준다`() {
        assertNull(client.getServiceLogs(web))
        assertNull(client.getServiceMetrics(web, VmMetricsPeriod.HOUR))

        client.deployService(web, request, "op-deploy")

        assertEquals(false, client.getServiceLogs(web)?.complete)
        assertEquals(60, client.getServiceMetrics(web, VmMetricsPeriod.HOUR)?.size)
        assertEquals(48, client.getServiceMetrics(web, VmMetricsPeriod.DAY)?.size)
    }

    @Test
    fun `failWith를 지정하면 그 오류로 실패한다`() {
        client.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE))

        val e = assertFailsWith<BusinessException> { client.deployService(web, request, "op-deploy") }

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, e.errorCode)
    }
}
