package com.gsmsv.api.infra.build

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.config.InfraProfiles
import com.gsmsv.api.infra.job.FakeJobInfraClient
import com.gsmsv.api.infra.job.InfraJob
import com.gsmsv.api.infra.job.InfraJobAccepted
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Go 연동 전까지 쓰는 모의 구현 (`dev`·`local`). 받은 요청을 기억해 테스트에서 검사할 수 있다.
 *
 * 빌드는 받자마자 성공한 것으로 [FakeJobInfraClient]에 넣고, 계약의 이미지 이름 규칙(`{저장소}/{app_id}/{service_id}:{deployment_id}`)으로
 * 결과 이미지를 만든다. 로그는 끝까지 읽은(`complete`) 몇 줄을 준다.
 * 같은 멱등 키로 다시 부르면 처음 작업을 다시 준다. 같은 키에 요청이 다르면 Infra의 422처럼 `GATEWAY_SYNC_FAILED`로 실패한다. [failWith]를 지정하면 다음 호출부터 그 오류로 실패한다.
 */
@Component
@Profile(InfraProfiles.MOCK)
class FakeBuildInfraClient(
    private val jobs: FakeJobInfraClient,
    private val clock: Clock = Clock.systemUTC(),
) : BuildInfraClient {
    data class CreateCall(
        val request: InfraBuildRequest,
        val idempotencyKey: String,
    )

    val createCalls: MutableList<CreateCall> = CopyOnWriteArrayList()

    private val builds = ConcurrentHashMap<String, InfraBuildState>()

    /** 멱등 키별로 받은 요청과 돌려준 작업. 요청까지 기억해야 키 재사용을 가릴 수 있다 */
    private val accepted = ConcurrentHashMap<String, Pair<InfraBuildRequest, InfraJobAccepted>>()
    private val jobSequence = AtomicLong()
    private val failure = AtomicReference<BusinessException?>(null)

    /** 빌드 기록을 직접 넣는다 (실패한 빌드나 진행 중인 빌드를 흉내 낼 때) */
    fun put(state: InfraBuildState) {
        builds[state.deploymentId] = state
    }

    /** 빌드 기록을 지운다 (Infra가 다시 떠 기록을 잃은 경우) */
    fun remove(deploymentId: String) {
        builds.remove(deploymentId)
    }

    fun failWith(exception: BusinessException?) = failure.set(exception)

    fun reset() {
        createCalls.clear()
        builds.clear()
        accepted.clear()
        failure.set(null)
    }

    override fun createBuild(
        request: InfraBuildRequest,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { (previous, job) ->
            // Infra는 같은 키에 본문이 다르면 422를 주고, Http 구현은 이를 GATEWAY_SYNC_FAILED로 바꾼다
            if (previous != request) throw BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)
            return job
        }
        if (builds.containsKey(request.deploymentId)) throw BusinessException(ErrorCode.CONFLICT)

        createCalls += CreateCall(request, idempotencyKey)
        val now = Instant.now(clock)
        builds[request.deploymentId] =
            InfraBuildState(
                deploymentId = request.deploymentId,
                status = "succeeded",
                stage = "pushing",
                builder = "dockerfile",
                image = "$REGISTRY/${request.appId}/${request.serviceId}:${request.deploymentId}",
                startedAt = now,
                finishedAt = now,
            )

        val jobId = "job-fakebuild${jobSequence.incrementAndGet()}"
        jobs.put(
            InfraJob(
                jobId = jobId,
                type = "build.run",
                resourceId = request.deploymentId,
                status = "succeeded",
                stage = "pushing",
                queuePosition = 0,
            ),
        )
        return InfraJobAccepted(jobId = jobId, status = "queued", queuePosition = 0)
            .also { accepted[idempotencyKey] = request to it }
    }

    override fun getBuild(deploymentId: String): InfraBuildState? {
        failure.get()?.let { throw it }
        return builds[deploymentId]
    }

    /** 커서와 상관없이 같은 줄을 준다. 끝난 빌드면 끝까지 읽은 것으로 둔다 */
    override fun getBuildLogs(
        deploymentId: String,
        cursor: String?,
        limit: Int?,
    ): InfraLogPage? {
        failure.get()?.let { throw it }
        val state = builds[deploymentId] ?: return null
        val at = state.startedAt ?: Instant.now(clock)
        val lines =
            listOf("모의 빌드를 시작한다", "모의 이미지를 만든다", "모의 이미지를 올렸다")
                .take(limit ?: Int.MAX_VALUE)
                .map { InfraLogLine(at = at, text = it) }
        return InfraLogPage(lines = lines, nextCursor = "c-${lines.size}", complete = state.status in FINISHED)
    }

    private companion object {
        /** 계약 예시와 같은 가짜 저장소 주소 */
        const val REGISTRY = "registry.example.com"
        val FINISHED = setOf("succeeded", "failed", "canceled")
    }
}
