package com.gsmsv.api.github.service

import com.gsmsv.api.github.domain.GithubConnectionState
import com.gsmsv.api.github.repository.GithubConnectionStateRepository
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class GithubConnectionStateServiceTest {
    private val repository = mockk<GithubConnectionStateRepository>(relaxed = true)
    private val now = Instant.parse("2026-01-01T00:00:00Z")
    private val service = GithubConnectionStateService(repository, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `state를 발급하면 해시와 연결 id와 정리한 redirect와 5분 만료를 저장한다`() {
        val hash = slot<String>()
        val redirect = slot<String>()
        val expiresAt = slot<Instant>()
        every { repository.save(capture(hash), "ghc-4p8w2k9m1xza", capture(redirect), now, capture(expiresAt)) } returns Unit

        val state = service.issue("ghc-4p8w2k9m1xza", "/settings/connections")

        assertEquals(GithubConnectionStateService.sha256(state), hash.captured)
        assertFalse(hash.captured.contains(state), "원본 값은 저장하지 않는다")
        assertEquals("/settings/connections", redirect.captured)
        assertEquals(now.plus(GithubConnectionStateService.STATE_TTL), expiresAt.captured)
        assertTrue(state.length >= 43, "32바이트 이상의 랜덤 값")
    }

    @Test
    fun `발급할 때마다 다른 값이 나온다`() {
        assertNotEquals(service.issue("ghc-4p8w2k9m1xza", null), service.issue("ghc-4p8w2k9m1xza", null))
    }

    @Test
    fun `state를 소모하면 저장한 연결 id와 redirect를 돌려준다`() {
        every { repository.consume(GithubConnectionStateService.sha256("s1"), now) } returns
            GithubConnectionState("ghc-4p8w2k9m1xza", "/settings")

        val state = service.consume("s1")

        assertEquals("ghc-4p8w2k9m1xza", state.connectionId)
        assertEquals("/settings", state.redirect)
    }

    @Test
    fun `없거나 이미 쓴 state는 OAUTH_STATE_INVALID다`() {
        every { repository.consume(any(), any()) } returns null

        assertEquals(ErrorCode.OAUTH_STATE_INVALID, assertFailsWith<BusinessException> { service.consume("x") }.errorCode)
    }

    @Test
    fun `만료된 state 정리는 지운 개수를 돌려준다`() {
        every { repository.deleteExpired(now) } returns 3

        assertEquals(3, service.deleteExpired())
    }

    @Test
    fun `redirect는 안전한 상대 경로만 받고 나머지는 슬래시로 바꾼다`() {
        val ok = listOf("/", "/settings/connections", "/settings?tab=github")
        val bad = listOf(null, "", "settings", "//evil.com", "/\\evil.com", "https://evil.com", "/a#b")

        ok.forEach { assertEquals(it, GithubConnectionStateService.sanitizeRedirect(it), it) }
        bad.forEach { assertEquals("/", GithubConnectionStateService.sanitizeRedirect(it), it) }
    }
}
