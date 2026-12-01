package com.gsmsv.api.infra.vm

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
 * 작업은 받자마자 끝난 것으로 [FakeJobInfraClient]에 넣는다. 그래서 작업 상태를 폴링하는 쪽은 다음 조회에서 바로 끝을 본다.
 * 같은 멱등 키로 다시 부르면 처음 작업을 다시 준다. [failWith]를 지정하면 다음 호출부터 그 오류로 실패한다.
 */
@Component
@Profile(InfraProfiles.MOCK)
class FakeVmInfraClient(
    private val jobs: FakeJobInfraClient,
    private val clock: Clock = Clock.systemUTC(),
) : VmInfraClient {
    data class CreateCall(
        val request: InfraVmCreateRequest,
        val idempotencyKey: String,
    )

    data class DeleteCall(
        val vmId: String,
        val idempotencyKey: String,
    )

    data class PowerCall(
        val vmId: String,
        val action: InfraVmPowerAction,
        val idempotencyKey: String,
    )

    data class ResizeCall(
        val vmId: String,
        val request: InfraVmResizeRequest,
        val idempotencyKey: String,
    )

    val createCalls: MutableList<CreateCall> = CopyOnWriteArrayList()
    val deleteCalls: MutableList<DeleteCall> = CopyOnWriteArrayList()
    val powerCalls: MutableList<PowerCall> = CopyOnWriteArrayList()
    val resizeCalls: MutableList<ResizeCall> = CopyOnWriteArrayList()

    private val vms = ConcurrentHashMap<String, InfraVmState>()
    private val accepted = ConcurrentHashMap<String, InfraJobAccepted>()
    private val jobSequence = AtomicLong()
    private val failure = AtomicReference<BusinessException?>(null)

    fun failWith(exception: BusinessException?) = failure.set(exception)

    fun reset() {
        createCalls.clear()
        deleteCalls.clear()
        powerCalls.clear()
        resizeCalls.clear()
        vms.clear()
        accepted.clear()
        failure.set(null)
    }

    override fun createVm(
        request: InfraVmCreateRequest,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }
        if (vms.containsKey(request.id)) throw BusinessException(ErrorCode.CONFLICT)

        createCalls += CreateCall(request, idempotencyKey)
        vms[request.id] =
            InfraVmState(
                id = request.id,
                node = request.node,
                vmid = request.vmid,
                power = VmPower.RUNNING,
                vcpu = request.vcpu,
                memoryMb = request.memoryMb,
                ssdGb = request.ssdGb,
                lock = null,
                provisioned = true,
                observedAt = Instant.now(clock),
            )
        return accept(idempotencyKey, type = "vm.create", resourceId = request.id, lastStage = "networking")
    }

    override fun deleteVm(
        vmId: String,
        idempotencyKey: String,
    ): InfraJobAccepted? {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }

        deleteCalls += DeleteCall(vmId, idempotencyKey)
        vms.remove(vmId) ?: return null
        return accept(idempotencyKey, type = "vm.delete", resourceId = vmId, lastStage = "running")
    }

    /** 이미 그 상태여도 성공으로 끝낸다. 모의 구현이라 켜진 VM의 vCPU·메모리 적용 대기는 다시 켤 때 바로 푼다 */
    override fun powerVm(
        vmId: String,
        action: InfraVmPowerAction,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }
        val state = vms[vmId] ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        powerCalls += PowerCall(vmId, action, idempotencyKey)
        val power =
            when (action) {
                InfraVmPowerAction.START, InfraVmPowerAction.REBOOT -> VmPower.RUNNING
                InfraVmPowerAction.STOP, InfraVmPowerAction.SHUTDOWN -> VmPower.STOPPED
            }
        vms[vmId] = state.copy(power = power, restartRequired = false, observedAt = Instant.now(clock))
        return accept(idempotencyKey, type = "vm.power", resourceId = vmId, lastStage = "running")
    }

    /** 디스크를 줄이면 Infra처럼 접수 전에 거절한다. 켜진 VM의 vCPU·메모리를 바꾸면 다시 켜기를 기다리는 것으로 둔다 */
    override fun resizeVm(
        vmId: String,
        request: InfraVmResizeRequest,
        idempotencyKey: String,
    ): InfraJobAccepted {
        failure.get()?.let { throw it }
        accepted[idempotencyKey]?.let { return it }
        val state = vms[vmId] ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (request.ssdGb != null && request.ssdGb < state.ssdGb) throw BusinessException(ErrorCode.DISK_SHRINK_NOT_ALLOWED)

        resizeCalls += ResizeCall(vmId, request, idempotencyKey)
        val cpuOrMemoryChanged =
            (request.vcpu != null && request.vcpu != state.vcpu) || (request.memoryMb != null && request.memoryMb != state.memoryMb)
        vms[vmId] =
            state.copy(
                vcpu = request.vcpu ?: state.vcpu,
                memoryMb = request.memoryMb ?: state.memoryMb,
                ssdGb = request.ssdGb ?: state.ssdGb,
                restartRequired = state.restartRequired || (cpuOrMemoryChanged && state.power == VmPower.RUNNING),
                observedAt = Instant.now(clock),
            )
        return accept(idempotencyKey, type = "vm.resize", resourceId = vmId, lastStage = "running")
    }

    override fun getVm(vmId: String): InfraVmState? {
        failure.get()?.let { throw it }
        return vms[vmId]
    }

    private fun accept(
        idempotencyKey: String,
        type: String,
        resourceId: String,
        lastStage: String,
    ): InfraJobAccepted {
        val jobId = "job-fake${jobSequence.incrementAndGet()}"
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
}
