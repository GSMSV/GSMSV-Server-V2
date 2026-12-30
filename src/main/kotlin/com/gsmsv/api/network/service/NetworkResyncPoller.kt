package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.infra.health.InfraHealthClient
import com.gsmsv.api.network.config.NetworkResyncProperties
import com.gsmsv.api.network.repository.NetworkResyncStateRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

private val log = KotlinLogging.logger {}

/**
 * Infra가 다시 떴을 때(`boot_id`가 바뀜)와 정해진 간격마다 모든 대상의 원하는 상태를 다시 보낸다 (내부 API 공통 규약 7장, #302).
 *
 * 서버가 여러 대여도 한 대만 돌도록 세션 잠금을 쥔 채 돈다. 전체를 보내는 동안 DB 트랜잭션을 열어 두지 않으려고
 * 다른 폴러의 트랜잭션 잠금(`pg_try_advisory_xact_lock`)을 쓰지 않는다. 마지막으로 보낸 기록은 DB에 두어 다른 서버가 같은 일을 되풀이하지 않는다.
 *
 * 보내지 못한 대상은 메모리에 두고 다음 확인 때 그것만 다시 보낸다. 대상 하나가 계속 실패해도 전체를 되풀이하지 않게 하려는 것이다.
 * 남은 대상이 없어야 그 `boot_id`를 처리한 것으로 적는다. 그 전에 서버가 바뀌거나 다시 뜨면 전체를 처음부터 보낸다.
 */
class NetworkResyncPoller(
    private val resyncService: NetworkResyncService,
    private val healthClient: InfraHealthClient,
    private val stateRepository: NetworkResyncStateRepository,
    private val sessionLock: SessionAdvisoryLock,
    private val properties: NetworkResyncProperties,
    private val executor: ExecutorService,
    private val clock: Clock = Clock.systemUTC(),
) : AutoCloseable {
    private data class Unsent(
        val bootId: String,
        val targets: List<NetworkTarget>,
    )

    private data class Pass(
        val unsent: List<NetworkTarget>,
        val interrupted: Boolean,
    )

    private val running = AtomicBoolean(false)

    // 실행기의 스레드 하나만 읽고 쓴다
    private var unsent: Unsent? = null

    @Scheduled(
        initialDelayString = "\${gsmsv.network.resync.check-interval:PT30S}",
        fixedDelayString = "\${gsmsv.network.resync.check-interval:PT30S}",
    )
    fun poll() {
        // 앞 회차가 아직 보내는 중이면 넘어간다
        if (!running.compareAndSet(false, true)) return
        try {
            executor.execute {
                try {
                    runOnce()
                } finally {
                    running.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            // 서버가 내려가는 중이다
            running.set(false)
        }
    }

    override fun close() {
        executor.shutdownNow()
    }

    private fun runOnce() {
        try {
            sessionLock.tryWithLock(RESYNC_LOCK_KEY, ::resyncIfNeeded)
        } catch (e: Exception) {
            log.error(e) { "네트워크 상태 재전송을 하지 못했다. 다음 확인 때 다시 한다" }
        }
    }

    private fun resyncIfNeeded() {
        // 보내기 전에 읽은 값을 적는다. 보내는 도중에 Infra가 다시 뜨면 다음 확인 때 값이 달라 처음부터 다시 보낸다
        val bootId =
            try {
                healthClient.bootId()
            } catch (e: BusinessException) {
                log.warn { "Infra 상태를 확인하지 못해 재전송을 미룬다: code=${e.errorCode}" }
                return
            }
        val state = stateRepository.find()
        val startedAt = clock.instant()
        val due = state.lastFullSentAt?.let { !startedAt.isBefore(it.plus(properties.interval)) } ?: true
        val retry = unsent?.takeIf { it.bootId == bootId }?.targets
        val full = due || (retry == null && state.handledBootId != bootId)
        val targets =
            when {
                full -> resyncService.targets()
                retry != null -> retry
                else -> return
            }

        val pass = send(targets, bootId)
        unsent = if (pass.unsent.isEmpty()) null else Unsent(bootId, pass.unsent)
        if (full) {
            log.info { "네트워크 상태를 다시 보냈다: 대상=${targets.size}, 못 보냄=${pass.unsent.size}, Infra 재시작=${state.handledBootId != bootId}" }
            if (!pass.interrupted) stateRepository.recordFullSent(startedAt)
        }
        if (pass.unsent.isEmpty() && state.handledBootId != bootId) stateRepository.recordBootHandled(bootId)
    }

    /** 하나가 실패해도 나머지를 보낸다. 단, Infra가 내려갔거나 다시 떴으면 나머지도 모두 헛일이라 멈추고 다음 확인 때 이어서 한다 */
    private fun send(
        targets: List<NetworkTarget>,
        bootId: String,
    ): Pass {
        val failed = mutableListOf<NetworkTarget>()
        targets.forEachIndexed { index, target ->
            if (Thread.currentThread().isInterrupted) return Pass(failed + targets.drop(index), interrupted = true)
            try {
                resyncService.send(target)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return Pass(failed + targets.drop(index), interrupted = true)
            } catch (e: Exception) {
                val code = (e as? BusinessException)?.errorCode
                if (code == null) {
                    log.error(e) { "네트워크 상태를 다시 보내지 못했다: target=$target" }
                } else {
                    log.warn { "네트워크 상태를 다시 보내지 못했다: target=$target, code=$code" }
                }
                failed += target
                if (!isSameInfra(bootId)) return Pass(failed + targets.drop(index + 1), interrupted = true)
            }
        }
        return Pass(failed, interrupted = false)
    }

    private fun isSameInfra(bootId: String): Boolean =
        try {
            healthClient.bootId() == bootId
        } catch (_: BusinessException) {
            false
        }

    private companion object {
        // 다른 폴러의 잠금 번호(7_770_077~7_770_084, 7_770_090)와 겹치지 않게 한다
        const val RESYNC_LOCK_KEY = 7_770_085L
    }
}
