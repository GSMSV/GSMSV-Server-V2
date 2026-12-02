package com.gsmsv.api.github.service

import com.gsmsv.api.github.domain.GithubConnectionStatus
import com.gsmsv.api.github.repository.GithubConnectionRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class GithubConnectionTimeoutPollerTest {
    private val repository = mockk<GithubConnectionRepository>(relaxed = true)
    private val now = Instant.parse("2026-01-01T00:10:00Z")
    private val poller = GithubConnectionTimeoutPoller(repository, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `5분 전부터 connecting인 연결을 failed로 바꾼다`() {
        every { repository.failStaleConnecting(any(), any(), any(), any()) } returns 2

        poller.poll()

        verify {
            repository.failStaleConnecting(
                GithubConnectionStatus.CONNECTING,
                GithubConnectionStatus.FAILED,
                now.minus(GithubConnectionStateService.STATE_TTL),
                now,
            )
        }
    }
}
