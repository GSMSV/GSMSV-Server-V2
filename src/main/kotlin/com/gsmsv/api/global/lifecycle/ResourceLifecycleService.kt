package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationResource
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val log = KotlinLogging.logger {}

/**
 * 만료 시각이 지난 자원을 찾아 단계(임박 알림 → 정지 → 삭제)를 처리한다 (Contracts-V2 기능별 정책 8번 "자원 수명 공통 처리").
 *
 * 자원마다 따로 트랜잭션을 열어, 한 자원이 실패해도 다른 자원은 처리한다. 실패한 자원은 다음 회차에 다시 본다.
 * 고른 뒤 처리하기 전에 사용자가 연장·삭제했을 수 있어, 로더로 다시 읽은 값으로 한 번 더 고른다.
 */
@Service
class ResourceLifecycleService(
    private val handlers: List<ExpiringResourceHandler<*>>,
    private val stateRepository: LifecycleStateRepository,
    private val operationService: OperationService,
    private val notificationSender: NotificationSender,
    private val auditRecorder: AuditRecorder,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val itemTransaction =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    /** 한 회차. 서버 한 대만 부르도록 [ResourceLifecycleScheduler]가 잠금을 잡는다 */
    fun runOnce() {
        val now = clock.instant()
        handlers.forEach { runHandler(it, now) }
    }

    private fun <T : ExpiringResource> runHandler(
        handler: ExpiringResourceHandler<T>,
        now: Instant,
    ) {
        val due = handler.findDue(now.plus(ResourceLifetime.EXTEND_WINDOW))
        if (due.isEmpty()) return
        val states = stateRepository.findAllById(due.map { grnOf(it) }).associateBy { it.resourceGrn }
        for (resource in due) {
            val grn = grnOf(resource)
            val step = ExpiryStep.plan(resource.lifecycleStatus, resource.expiresAt, states[grn], now)
            if (step == ExpiryStep.Skip) continue
            try {
                itemTransaction.executeWithoutResult { apply(handler, grn, step, now) }
            } catch (e: RuntimeException) {
                log.error(e) { "만료 처리 실패, 다음 회차에 다시 한다: grn=$grn, step=$step" }
            }
        }
    }

    private fun <T : ExpiringResource> apply(
        handler: ExpiringResourceHandler<T>,
        grn: String,
        planned: ExpiryStep,
        now: Instant,
    ) {
        val action =
            when (planned) {
                is ExpiryStep.Notify -> Action.VIEW
                ExpiryStep.Suspend, ExpiryStep.RetryStop -> Action.EXPIRE_SUSPEND
                ExpiryStep.Delete -> Action.EXPIRE_DELETE
                ExpiryStep.Skip -> return
            }
        // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지난다
        val resource = handler.load(grn, action)
        val state = stateRepository.findByIdOrNull(grn)
        if (ExpiryStep.plan(resource.lifecycleStatus, resource.expiresAt, state, now) != planned) return
        // 만드는 중·삭제 중이거나 끝나지 않은 작업(복원·사양 변경 등)이 있으면 그 작업이 끝난 뒤 다음 회차에 한다
        if (planned !is ExpiryStep.Notify && operationService.hasUnfinished(resource, OperationType.entries)) return

        when (planned) {
            is ExpiryStep.Notify -> {
                val record = state ?: LifecycleState(grn, resource.expiresAt, now)
                record.recordNotice(resource.expiresAt, planned.notice, now)
                stateRepository.save(record)
                notify(handler, resource, planned.notice)
            }

            ExpiryStep.Suspend -> {
                handler.suspend(resource)
                auditRecorder.record(SystemActor, AuditEventType.EXPIRY_SUSPEND, grn)
                val record = state ?: LifecycleState(grn, resource.expiresAt, now)
                record.recordNotice(resource.expiresAt, ExpiryNotice.SUSPENDED, now)
                record.beginStop(now)
                val result = handler.stop(resource, attempt = 0)
                record.recordStop(result.stopped, result.requested, now)
                stateRepository.save(record)
                notify(handler, resource, ExpiryNotice.SUSPENDED)
            }

            ExpiryStep.RetryStop -> {
                // 계획이 RetryStop이면 기록이 있다
                val record = checkNotNull(state)
                val result = handler.stop(resource, record.stopAttempts)
                record.recordStop(result.stopped, result.requested, now)
                stateRepository.save(record)
            }

            ExpiryStep.Delete -> {
                handler.delete(resource)
                // 삭제가 끝나면 기록이 쓸모없다. 삭제가 실패해 다시 하게 되면 그때 다시 만든다
                state?.let { stateRepository.delete(it) }
            }

            ExpiryStep.Skip -> {}
        }
    }

    private fun <T : ExpiringResource> notify(
        handler: ExpiringResourceHandler<T>,
        resource: T,
        notice: ExpiryNotice,
    ) {
        val label = handler.label
        val (title, body) =
            when (val before = notice.before) {
                null -> {
                    "$label 사용 기간이 끝나 정지했습니다" to
                        "'${resource.name}' $label 사용 기간이 끝나 정지했습니다. " +
                        "${format(ResourceLifetime.deleteAt(resource.expiresAt))}까지 연장하지 않으면 삭제됩니다."
                }

                else -> {
                    "$label 사용 기간이 ${before.toDays()}일 남았습니다" to
                        "'${resource.name}' $label 사용 기간이 ${format(resource.expiresAt)}에 끝납니다. " +
                        "연장하지 않으면 그때 정지되고 3일 뒤 삭제됩니다."
                }
            }
        notificationSender.send(
            resource.owner,
            NotificationMessage(notice.category, title, body, NotificationResource(grnOf(resource), resource.name)),
        )
    }

    private fun grnOf(resource: ExpiringResource) = GrnParser.format(resource.owner.id, resource.id)

    private companion object {
        // 사용자에게 보이는 시각은 한국 시간으로 적는다
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Seoul"))

        fun format(instant: Instant): String = TIME_FORMAT.format(instant)
    }
}
