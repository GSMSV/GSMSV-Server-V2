package com.gsmsv.api.github.service

import com.gsmsv.api.github.domain.GithubConnectionStatus
import com.gsmsv.api.github.repository.GithubConnectionRepository
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/** 5분 안에 끝나지 않은 연결 시도(`connecting`)를 `failed`로 돌린다 (Contracts-V2 `openapi/github.yaml` "상태" 표). */
@Component
class GithubConnectionTimeoutPoller(
    private val repository: GithubConnectionRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Scheduled(fixedDelayString = "\${gsmsv.github.timeout-poll-interval:PT1M}")
    @Transactional
    fun poll() {
        val now = Instant.now(clock)
        repository.failStaleConnecting(
            GithubConnectionStatus.CONNECTING,
            GithubConnectionStatus.FAILED,
            now.minus(GithubConnectionStateService.STATE_TTL),
            now,
        )
    }
}
