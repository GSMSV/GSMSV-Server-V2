package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

private val log = KotlinLogging.logger {}

/**
 * 시작했지만 아직 Infra에 맡기지 못한 VM 삭제를 이어서 한다. 만료 처리·팀 해체가 시작만 해 둔 삭제와,
 * 커밋한 뒤 서버가 죽어 끝나지 않은 채 남은 삭제가 대상이다.
 *
 * 서버가 여러 대여도 한 대만 돌도록 잠근다. Infra를 부르므로 다른 폴러처럼 트랜잭션 잠금을 쓰지 않고 세션 잠금을 쓴다.
 * 맡기지 못하면 [VmDeletionService.handOver]가 실패로 끝내므로 같은 operation을 계속 붙들지 않는다.
 */
@Component
@ConditionalOnProperty("gsmsv.operation.job-poll-enabled", havingValue = "true", matchIfMissing = true)
class VmDeletionPoller(
    private val operationService: OperationService,
    private val loader: ServiceResourceLoader,
    private val reader: VmResourceReader,
    private val deletionService: VmDeletionService,
    private val sessionLock: SessionAdvisoryLock,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Scheduled(fixedDelayString = "\${gsmsv.operation.job-poll-interval:PT2S}")
    fun poll() {
        // 대부분의 회차에는 할 일이 없다. 잠금용 연결을 잡기 전에 먼저 본다
        if (waiting().isEmpty()) return
        sessionLock.tryWithLock(POLL_LOCK_KEY) { waiting().forEach(::process) }
    }

    private fun waiting(): List<Operation> {
        val startedBefore = clock.instant().minus(REQUEST_GRACE)
        return operationService.pendingLocal(OperationType.VM_DELETE).filter { !it.createdAt.isAfter(startedBefore) }
    }

    private fun process(waiting: Operation) {
        try {
            // 앞 항목이 오래 걸리는 동안 삭제 요청이 끝냈거나 맡겼을 수 있다. 목록에서 읽은 값은 낡았으므로 다시 읽는다
            val operation = operationService.current(waiting.id)
            if (operation.finishedAt != null || operation.jobId != null) return
            // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
            val vm =
                try {
                    loader.load(SystemActor, requireNotNull(operation.targetGrn), Action.DELETE, reader)
                } catch (e: BusinessException) {
                    log.warn { "이미 지워진 VM의 삭제 작업을 끝낸다: operationId=${operation.id}, code=${e.errorCode}" }
                    operationService.finishWithoutJob(operation.id, error = null)
                    return
                }
            deletionService.handOver(operation, vm)
        } catch (e: RuntimeException) {
            log.error(e) { "VM 삭제를 이어서 하지 못했다. 다음 폴링에서 다시 한다: operationId=${waiting.id}" }
        }
    }

    internal companion object {
        // 다른 폴러의 잠금 번호(7_770_077~7_770_083, 7_770_085, 7_770_090)와 겹치지 않게 한다
        private const val POLL_LOCK_KEY = 7_770_084L

        /** Infra 호출 하나의 최대 시간. `gsmsv.infra`의 연결(2초)·읽기(10초) 제한을 더한 값이다 */
        private val INFRA_CALL_LIMIT: Duration = Duration.ofSeconds(12)

        /**
         * 등록한 지 이만큼 지난 것만 본다. 삭제 요청이 직접 맡기는 중인 operation을 함께 처리하지 않으려는 것이다.
         * 요청은 차례를 두 번(포트·라우트) 기다리고 Infra를 세 번 부른다. 여기에 DB 연결을 기다리고 결과를 적는 여유를 더한다.
         * 겹치면 한쪽은 실패로 끝내고 한쪽은 지우기를 맡겨 operation과 실제가 어긋날 수 있다
         */
        val REQUEST_GRACE: Duration =
            SessionAdvisoryLock.WAIT_LIMIT
                .multipliedBy(2)
                .plus(INFRA_CALL_LIMIT.multipliedBy(3))
                .plus(Duration.ofSeconds(30))
    }
}
