package com.gsmsv.api.user.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.user.client.ExternalIdentity
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.repository.UserConnectionRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UserConnectionWriterTest {
    private val repository = mockk<UserConnectionRepository>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val service = UserConnectionWriter(repository, auditRecorder)

    @Test
    fun `새 외부 계정을 저장하고 provider만 감사 로그에 남긴다`() {
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.GITHUB) } returns false
        every { repository.insertIfAbsent(USER_ID, "GITHUB", EXTERNAL_ID, "표시 이름", any()) } returns 1

        service.link(USER_ID, ConnectionProvider.GITHUB, ExternalIdentity(EXTERNAL_ID, "표시 이름"))

        verify {
            auditRecorder.record(
                UserActor(USER_ID),
                AuditEventType.USER_CONNECTION_CREATE,
                USER_ID,
                mapOf("provider" to "github"),
            )
        }
    }

    @Test
    fun `내 계정에 같은 provider가 있으면 CONNECTION_EXISTS로 막는다`() {
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.GITHUB) } returns true

        assertEquals(
            ErrorCode.CONNECTION_EXISTS,
            assertFailsWith<BusinessException> {
                service.link(USER_ID, ConnectionProvider.GITHUB, ExternalIdentity(EXTERNAL_ID, "표시 이름"))
            }.errorCode,
        )
        verify(exactly = 0) { repository.insertIfAbsent(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `다른 사용자에게 이미 연결된 외부 계정은 ALREADY_LINKED로 막는다`() {
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.GITHUB) } returns false
        every { repository.insertIfAbsent(USER_ID, "GITHUB", EXTERNAL_ID, "표시 이름", any()) } returns 0
        every { repository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.GITHUB) } returnsMany listOf(false, false)

        assertEquals(
            ErrorCode.ALREADY_LINKED,
            assertFailsWith<BusinessException> {
                service.link(USER_ID, ConnectionProvider.GITHUB, ExternalIdentity(EXTERNAL_ID, "표시 이름"))
            }.errorCode,
        )
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `연결이 없으면 NOT_FOUND이고 감사 로그를 남기지 않는다`() {
        every { repository.deleteConnection(USER_ID, ConnectionProvider.DISCORD) } returns 0

        assertEquals(
            ErrorCode.NOT_FOUND,
            assertFailsWith<BusinessException> { service.disconnect(USER_ID, ConnectionProvider.DISCORD) }.errorCode,
        )
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `연결 해제를 provider와 함께 감사 로그에 남긴다`() {
        every { repository.deleteConnection(USER_ID, ConnectionProvider.DISCORD) } returns 1

        service.disconnect(USER_ID, ConnectionProvider.DISCORD)

        verify {
            auditRecorder.record(
                UserActor(USER_ID),
                AuditEventType.USER_CONNECTION_DELETE,
                USER_ID,
                mapOf("provider" to "discord"),
            )
        }
    }

    private companion object {
        const val USER_ID = "user-0123456789ab"
        const val EXTERNAL_ID = "123456789"
    }
}
