package com.gsmsv.api.global.idempotency

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.UUID

private val log = KotlinLogging.logger {}

/** 키를 점유하려 한 결과 */
sealed interface ClaimResult {
    /** 처음 온 요청이다. 처리한 뒤 [IdempotencyService.complete] 또는 [IdempotencyService.release]를 부른다 */
    data class Claimed(
        val claimToken: String,
        val requestHash: String,
    ) : ClaimResult

    /** 같은 요청을 이미 처리했다. 저장한 응답을 그대로 돌려준다 */
    class Replay(
        val response: StoredResponse,
    ) : ClaimResult

    /** 같은 키에 다른 요청이 왔다 */
    data object Mismatch : ClaimResult

    /** 같은 요청을 아직 처리 중이다 */
    data object InProgress : ClaimResult
}

/**
 * `Idempotency-Key` 처리. 키는 사용자마다 따로 센다.
 *
 * 각 메서드가 SQL 한 문장이라 트랜잭션을 걸지 않는다. 엔드포인트의 트랜잭션과 섞이면 실패한 처리와 함께 점유도 되돌려지지 않거나,
 * 처리 중 표시가 커밋 전이라 다른 요청에 보이지 않기 때문이다.
 */
@Service
class IdempotencyService(
    private val repository: IdempotencyKeyRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun claim(
        userId: String,
        key: String,
        requestHash: String,
    ): ClaimResult {
        // 점유에 실패한 뒤 조회하기 전에 앞 요청이 실패해 행을 지웠을 수 있다. 그때만 한 번 더 점유해 본다
        repeat(CLAIM_ATTEMPTS) {
            val now = clock.instant()
            val token = UUID.randomUUID().toString()
            if (repository.tryClaim(userId, key, requestHash, token, now, now.plus(LEASE))) return ClaimResult.Claimed(token, requestHash)

            val existing = repository.find(userId, key, now) ?: return@repeat
            return when {
                existing.requestHash != requestHash -> ClaimResult.Mismatch
                existing.response == null -> ClaimResult.InProgress
                else -> ClaimResult.Replay(existing.response)
            }
        }
        return ClaimResult.InProgress
    }

    fun complete(
        userId: String,
        key: String,
        claim: ClaimResult.Claimed,
        response: StoredResponse,
    ) {
        val now = clock.instant()
        val saved = repository.complete(userId, key, claim.claimToken, claim.requestHash, response, now, now.plus(TTL))
        // 점유 시간이 지나 다른 요청이 키를 가져간 경우다. 그 요청이 이미 같은 처리를 하고 있어 되돌릴 수 없다
        if (!saved) log.warn { "처리 시간이 점유 시간을 넘겨 다른 요청이 멱등 키를 가져갔습니다. user_id=$userId" }
    }

    fun release(
        userId: String,
        key: String,
        claim: ClaimResult.Claimed,
    ) = repository.release(userId, key, claim.claimToken)

    fun deleteExpired(): Int = repository.deleteExpired(clock.instant())

    companion object {
        /** 처음 응답을 다시 보내 주는 기간 */
        val TTL: Duration = Duration.ofHours(24)

        /** 처리 중 점유 시간. 서버가 처리 중에 죽어도 이 시간이 지나면 같은 키로 다시 시도할 수 있다 */
        val LEASE: Duration = Duration.ofMinutes(5)

        private const val CLAIM_ATTEMPTS = 2
    }
}

/** 만료된 멱등 키를 주기적으로 지운다. 지우기는 멱등이라 인스턴스가 여러 개여도 같이 돌려도 된다 */
@Component
class IdempotencyKeyCleaner(
    private val service: IdempotencyService,
) {
    @Scheduled(fixedDelayString = "\${gsmsv.idempotency.cleanup-interval:PT10M}")
    fun cleanUp() {
        val deleted = service.deleteExpired()
        if (deleted > 0) log.info { "만료된 멱등 키를 지웠습니다. 개수=$deleted" }
    }
}
