package com.gsmsv.api.global.idempotency

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertIs

class IdempotencyServiceTest {
    private val repository = mockk<IdempotencyKeyRepository>(relaxed = true)
    private val now = Instant.parse("2026-01-01T00:00:00Z")
    private val service = IdempotencyService(repository, Clock.fixed(now, ZoneOffset.UTC))
    private val stored = StoredResponse(201, "application/json", null, "{}".toByteArray())

    @Test
    fun `처음 온 키는 5분 동안 점유한다`() {
        every { repository.tryClaim("user-1", "key", "hash", any(), now, now.plus(IdempotencyService.LEASE)) } returns true

        assertIs<ClaimResult.Claimed>(service.claim("user-1", "key", "hash"))
    }

    @Test
    fun `같은 요청을 처리했으면 저장한 응답을 돌려준다`() {
        every { repository.tryClaim(any(), any(), any(), any(), any(), any()) } returns false
        every { repository.find("user-1", "key", now) } returns IdempotencyRecord("hash", stored)

        val result = service.claim("user-1", "key", "hash")

        assertEquals(stored, assertIs<ClaimResult.Replay>(result).response)
    }

    @Test
    fun `같은 키에 다른 요청이면 Mismatch다`() {
        every { repository.tryClaim(any(), any(), any(), any(), any(), any()) } returns false
        every { repository.find("user-1", "key", now) } returns IdempotencyRecord("other", stored)

        assertEquals(ClaimResult.Mismatch, service.claim("user-1", "key", "hash"))
    }

    @Test
    fun `같은 키에 다른 요청이면 처리 중이어도 Mismatch다`() {
        every { repository.tryClaim(any(), any(), any(), any(), any(), any()) } returns false
        every { repository.find("user-1", "key", now) } returns IdempotencyRecord("other", null)

        assertEquals(ClaimResult.Mismatch, service.claim("user-1", "key", "hash"))
    }

    @Test
    fun `같은 요청이 처리 중이면 InProgress다`() {
        every { repository.tryClaim(any(), any(), any(), any(), any(), any()) } returns false
        every { repository.find("user-1", "key", now) } returns IdempotencyRecord("hash", null)

        assertEquals(ClaimResult.InProgress, service.claim("user-1", "key", "hash"))
    }

    @Test
    fun `점유에 실패한 뒤 행이 사라졌으면 한 번 더 점유한다`() {
        every { repository.tryClaim(any(), any(), any(), any(), any(), any()) } returnsMany listOf(false, true)
        every { repository.find("user-1", "key", now) } returns null

        assertIs<ClaimResult.Claimed>(service.claim("user-1", "key", "hash"))
    }

    @Test
    fun `응답은 24시간 동안 보관한다`() {
        val claim = ClaimResult.Claimed("token", "hash")

        service.complete("user-1", "key", claim, stored)

        verify { repository.complete("user-1", "key", "token", "hash", stored, now, now.plus(IdempotencyService.TTL)) }
    }

    @Test
    fun `점유를 풀면 점유한 토큰의 행만 지운다`() {
        service.release("user-1", "key", ClaimResult.Claimed("token", "hash"))

        verify { repository.release("user-1", "key", "token") }
    }
}
