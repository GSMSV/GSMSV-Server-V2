package com.gsmsv.api.audit.service

import com.gsmsv.api.audit.domain.AuditActorType
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.domain.AuditLog
import com.gsmsv.api.audit.repository.AuditLogRepository
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPageRequest
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AuditLogQueryServiceTest {
    private val repository = mockk<AuditLogRepository>()
    private val service = AuditLogQueryService(repository)

    @Test
    fun `limit보다 하나 더 읽히면 마지막 항목으로 다음 커서를 만든다`() {
        val logs = listOf(log(3, "2026-12-01T00:00:03Z"), log(2, "2026-12-01T00:00:02Z"), log(1, "2026-12-01T00:00:01Z"))
        every { repository.findPage(null, null, null, null, null, any()) } returns logs

        val page = service.list(AuditLogFilter(), CursorPageRequest(limit = 2))

        assertEquals(listOf("3", "2"), page.items.map { it.id })
        assertEquals(Cursor(Instant.parse("2026-12-01T00:00:02Z"), "2"), Cursor.decode(page.nextCursor!!))
    }

    @Test
    fun `마지막 페이지면 다음 커서가 없다`() {
        every { repository.findPage(any(), any(), any(), any(), any(), any()) } returns listOf(log(1, "2026-12-01T00:00:01Z"))

        val page = service.list(AuditLogFilter(), CursorPageRequest(limit = 2))

        assertNull(page.nextCursor)
    }

    @Test
    fun `거르기 조건과 커서 위치를 repository에 넘긴다`() {
        every { repository.findPage(any(), any(), any(), any(), any(), any()) } returns emptyList()
        val cursor = Cursor(Instant.parse("2026-12-01T00:00:02Z"), "2")

        service.list(
            AuditLogFilter(AuditEventType.VM_DELETE, USER_ID, TARGET),
            CursorPageRequest(cursor = cursor.encode(), limit = 20),
        )

        verify {
            repository.findPage(AuditEventType.VM_DELETE, USER_ID, TARGET, cursor.createdAt, 2L, match { it.pageSize == 21 })
        }
    }

    @Test
    fun `다른 목록의 커서처럼 id가 숫자가 아니면 INVALID_CURSOR다`() {
        val foreign = Cursor(Instant.parse("2026-12-01T00:00:02Z"), "vm-k3m9x2p7q4ta").encode()

        val exception = assertFailsWith<BusinessException> { service.list(AuditLogFilter(), CursorPageRequest(cursor = foreign)) }

        assertEquals(ErrorCode.INVALID_CURSOR, exception.errorCode)
    }

    @Test
    fun `응답의 주체 종류와 동작 이름은 소문자다`() {
        every { repository.findPage(any(), any(), any(), any(), any(), any()) } returns listOf(log(1, "2026-12-01T00:00:01Z"))

        val item = service.list(AuditLogFilter(), CursorPageRequest()).items.single()

        assertEquals("user", item.actorType)
        assertEquals("database_credentials_read", item.eventType)
    }

    private fun log(
        id: Long,
        createdAt: String,
    ): AuditLog {
        val log =
            AuditLog(
                requestId = "req-$id",
                actorType = AuditActorType.USER,
                actorId = USER_ID,
                eventType = AuditEventType.DATABASE_CREDENTIALS_READ,
                target = TARGET,
                createdAt = Instant.parse(createdAt),
            )
        // id는 DB가 채우는 값이라 테스트에서는 리플렉션으로 넣는다
        AuditLog::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(log, id)
        return log
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TARGET = "grn:team-4p8w2k9m1xza:db-k3m9x2p7q4ta"
    }
}
