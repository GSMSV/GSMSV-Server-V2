package com.gsmsv.api.infra.app

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.build.InfraLogLine
import com.gsmsv.api.infra.build.InfraLogPage
import com.gsmsv.api.infra.config.InfraProfiles
import com.gsmsv.api.infra.job.FakeJobInfraClient
import com.gsmsv.api.infra.job.InfraJob
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.VmMetricSample
import com.gsmsv.api.infra.vm.VmMetricsPeriod
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Go 연동 전까지 쓰는 모의 구현 (`dev`·`local`). 받은 요청을 기억해 테스트에서 검사할 수 있다.
 *
 * 작업은 받자마자 성공한 것으로 [FakeJobInfraClient]에 넣는다. 배포한 칸은 곧바로 `running`이고, `applied_key`는 그 배포의 멱등 키다.
 * 지우기는 Infra처럼 이미 없어도 작업을 받는다.
 * 같은 멱등 키로 다시 부르면 처음 작업을 다시 준다. [failWith]를 지정하면 다음 호출부터 그 오류로 실패한다.
 */
@Component
@Profile(InfraProfiles.MOCK)
class FakeAppRuntimeInfraClient(
    private val jobs: FakeJobInfraClient,
    private val clock: Clock = Clock.systemUTC(),
) : AppRuntimeInfraClient {
    data class DeployCall(
        val service: InfraServiceRef,
        val request: InfraServiceDeployRequest,
        val idempotencyKey: String,
    )

    data class ServiceCall(
        val service: InfraServiceRef,
        val idempotencyKey: String,
    )

    data class EnvironmentCall(
        val appId: String,
        val envId: String,
        val idempotencyKey: String,
    )

    data class AppCall(
        val appId: String,
        val idempotencyKey: String,
    )

    val deployCalls: MutableList<DeployCall> = CopyOnWriteArrayList()
    val restartCalls: MutableList<ServiceCall> = CopyOnWriteArrayList()
    val deleteServiceCalls: MutableList<ServiceCall> = CopyOnWriteArrayList()
    val deleteEnvironmentCalls: MutableList<EnvironmentCall> = CopyOnWriteArrayList()
    val deleteAppCalls: MutableList<AppCall> = CopyOnWriteArrayList()

    private val services = ConcurrentHashMap<InfraServiceRef, InfraServiceState>()
    private val accepted = ConcurrentHashMap<String, InfraJobAccepted>()
    private val jobSequence = AtomicLong()
    private val failure = AtomicReference<BusinessException?>(null)

    /** 칸 상태를 직접 넣는다 (`crash_loop`처럼 배포로 만들 수 없는 상태를 흉내 낼 때) */
    fun put(
        service: InfraServiceRef,
        state: InfraServiceState,
    ) {
        services[service] = state
    }

    fun failWith(exception: BusinessException?) = failure.set(exception)

    fun reset() {
        deployCalls.clear()
        restartCalls.clear()
        deleteServiceCalls.clear()
        deleteEnvironmentCalls.clear()
        deleteAppCalls.clear()
        services.clear()
        accepted.clear()
        failure.set(null)
    }

    override fun deployService(
        service: InfraServiceRef,
        request: InfraServiceDeployRequest,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }

        deployCalls += DeployCall(service, request, idempotencyKey)
        val now = Instant.now(clock)
        services[service] =
            InfraServiceState(
                serviceId = service.serviceId,
                envId = service.envId,
                appliedKey = idempotencyKey,
                image = request.image,
                phase = "running",
                ready = true,
                restarts = 0,
                startedAt = now,
                observedAt = now,
            )
        return accept(idempotencyKey, type = "service.deploy", resourceId = service.serviceId, lastStage = "rolling_out")
    }

    override fun getService(service: InfraServiceRef): InfraServiceState? {
        failure.get()?.let { throw it }
        return services[service]
    }

    /** 칸이 없으면 Infra의 404처럼 실패한다. Http 구현과 같이 `GATEWAY_SYNC_FAILED`로 바뀐다 */
    override fun restartService(
        service: InfraServiceRef,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }
        val state = services[service] ?: throw BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)

        restartCalls += ServiceCall(service, idempotencyKey)
        val now = Instant.now(clock)
        services[service] = state.copy(phase = "running", ready = true, restarts = 0, startedAt = now, observedAt = now)
        return accept(idempotencyKey, type = "service.restart", resourceId = service.serviceId, lastStage = "rolling_out")
    }

    override fun deleteService(
        service: InfraServiceRef,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }

        deleteServiceCalls += ServiceCall(service, idempotencyKey)
        services.remove(service)
        return accept(idempotencyKey, type = "service.delete", resourceId = service.serviceId, lastStage = "running")
    }

    override fun getServiceLogs(
        service: InfraServiceRef,
        cursor: String?,
        limit: Int?,
    ): InfraLogPage? {
        failure.get()?.let { throw it }
        val state = services[service] ?: return null
        val at = state.startedAt ?: Instant.now(clock)
        val lines =
            listOf("모의 서비스를 시작한다", "모의 서비스가 요청을 기다린다")
                .take(limit ?: Int.MAX_VALUE)
                .map { InfraLogLine(at = at, text = it) }
        return InfraLogPage(lines = lines, nextCursor = "c-${lines.size}", complete = false)
    }

    /** 점 간격은 계약과 같게 `HOUR` 1분, `DAY` 30분이다. 값은 고정이고 네트워크·디스크는 계약처럼 null이다 */
    override fun getServiceMetrics(
        service: InfraServiceRef,
        period: VmMetricsPeriod,
    ): List<VmMetricSample>? {
        failure.get()?.let { throw it }
        if (!services.containsKey(service)) return null
        val (step, count) =
            when (period) {
                VmMetricsPeriod.HOUR -> Duration.ofMinutes(1) to HOUR_POINTS
                VmMetricsPeriod.DAY -> Duration.ofMinutes(30) to DAY_POINTS
            }
        val last = Instant.ofEpochSecond(clock.instant().epochSecond / step.seconds * step.seconds)
        return (count - 1 downTo 0).map { back ->
            VmMetricSample(
                at = last.minus(step.multipliedBy(back.toLong())),
                cpuPercent = FAKE_CPU_PERCENT,
                memoryMb = FAKE_MEMORY_MB,
                netInBps = null,
                netOutBps = null,
                diskReadBps = null,
                diskWriteBps = null,
            )
        }
    }

    override fun deleteEnvironment(
        appId: String,
        envId: String,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }

        deleteEnvironmentCalls += EnvironmentCall(appId, envId, idempotencyKey)
        services.keys.removeIf { it.appId == appId && it.envId == envId }
        return accept(idempotencyKey, type = "env.delete", resourceId = envId, lastStage = "running")
    }

    override fun deleteApp(
        appId: String,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }

        deleteAppCalls += AppCall(appId, idempotencyKey)
        services.keys.removeIf { it.appId == appId }
        return accept(idempotencyKey, type = "app.delete", resourceId = appId, lastStage = "running")
    }

    private fun accept(
        idempotencyKey: String,
        type: String,
        resourceId: String,
        lastStage: String,
    ): InfraJobAccepted {
        val jobId = "job-fakeapp${jobSequence.incrementAndGet()}"
        jobs.put(
            InfraJob(
                jobId = jobId,
                type = type,
                resourceId = resourceId,
                status = "succeeded",
                stage = lastStage,
                queuePosition = 0,
            ),
        )
        return InfraJobAccepted(jobId = jobId, status = "queued", queuePosition = 0)
            .also { accepted[idempotencyKey] = it }
    }

    private companion object {
        const val HOUR_POINTS = 60
        const val DAY_POINTS = 48
        const val FAKE_CPU_PERCENT = 12.5
        const val FAKE_MEMORY_MB = 214.0
    }
}
