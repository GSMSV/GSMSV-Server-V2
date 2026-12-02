package com.gsmsv.api.audit.controller

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.dto.AuditLogResponse
import com.gsmsv.api.audit.service.AuditLogFilter
import com.gsmsv.api.audit.service.AuditLogQueryService
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.FakeTeamMembershipReader
import com.gsmsv.api.global.authorization.PlatformLoader
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant
import kotlin.test.assertEquals

@ApiWebMvcTest(AdminAuditLogController::class)
@Import(AdminAuditLogControllerTest.PlatformLoaderConfig::class)
class AdminAuditLogControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var auditLogQueryService: AuditLogQueryService

    @Test
    fun `관리자에게 snake_case 칸으로 목록을 돌려준다`() {
        every { auditLogQueryService.list(AuditLogFilter(), any()) } returns
            CursorPage(
                listOf(
                    AuditLogResponse(
                        id = "42",
                        requestId = "req-1",
                        actorType = "user",
                        actorId = OWNER,
                        eventType = "vm_delete",
                        target = VM_GRN,
                        details = mapOf("operation_id" to "op-k3m9x2p7"),
                        createdAt = Instant.parse("2026-12-01T00:00:00Z"),
                    ),
                ),
                "next",
            )

        mockMvc
            .get("/api/v2/admin/audit-logs") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value("42") }
                jsonPath("$.items[0].request_id") { value("req-1") }
                jsonPath("$.items[0].actor_type") { value("user") }
                jsonPath("$.items[0].actor_id") { value(OWNER) }
                jsonPath("$.items[0].event_type") { value("vm_delete") }
                jsonPath("$.items[0].target") { value(VM_GRN) }
                jsonPath("$.items[0].details.operation_id") { value("op-k3m9x2p7") }
                jsonPath("$.items[0].created_at") { value("2026-12-01T00:00:00Z") }
                jsonPath("$.next_cursor") { value("next") }
            }
    }

    @Test
    fun `event_type·actor·target을 거르기 조건으로 넘긴다`() {
        val filter = slot<AuditLogFilter>()
        every { auditLogQueryService.list(capture(filter), any()) } returns CursorPage(emptyList(), null)

        mockMvc
            .get("/api/v2/admin/audit-logs?event_type=vm_delete&actor=$OWNER&target=$VM_GRN") { bearer(tokens.admin(ADMIN)) }
            .andExpect { status { isOk() } }

        assertEquals(AuditLogFilter(AuditEventType.VM_DELETE, OWNER, VM_GRN), filter.captured)
    }

    @ParameterizedTest
    @CsvSource(
        "grn:team-c3d4e5f6g7h8:vm-k3m9x2p7q4ta",
        "grn:team-c3d4e5f6g7h8:vm-k3m9x2p7q4ta/snap-7qz3m8k2",
        "user-b2c3d4e5f6g7",
        "team-c3d4e5f6g7h8",
    )
    fun `target은 서비스 자원 GRN·하위 자원 표기·사용자·팀 id를 받는다`(target: String) {
        every { auditLogQueryService.list(any(), any()) } returns CursorPage(emptyList(), null)

        mockMvc
            .get("/api/v2/admin/audit-logs") {
                param("target", target)
                bearer(tokens.admin(ADMIN))
            }.andExpect { status { isOk() } }
    }

    @ParameterizedTest
    @CsvSource(
        "grn:team-c3d4e5f6g7h8:VM-k3m9x2p7q4ta, INVALID_GRN",
        "grn:team-c3d4e5f6g7h8:vm-k3m9x2p7q4ta/snap-bad, INVALID_GRN",
        "team-abc, INVALID_RESOURCE_ID",
        "platform, INVALID_RESOURCE_ID",
    )
    fun `target 형식이 틀리면 400이다`(
        target: String,
        code: String,
    ) {
        mockMvc
            .get("/api/v2/admin/audit-logs") {
                param("target", target)
                bearer(tokens.admin(ADMIN))
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value(code) }
            }

        verify(exactly = 0) { auditLogQueryService.list(any(), any()) }
    }

    @Test
    fun `event_type이 목록에 없으면 400이다`() {
        mockMvc
            .get("/api/v2/admin/audit-logs?event_type=VM_DELETE") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
                jsonPath("$.details.fields[0].field") { value("event_type") }
            }
    }

    @Test
    fun `actor가 사용자 id가 아니면 400이다`() {
        mockMvc
            .get("/api/v2/admin/audit-logs?actor=$TEAM") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_RESOURCE_ID") }
            }
    }

    @Test
    fun `관리자가 아니면 403이고 목록을 꺼내지 않는다`() {
        mockMvc
            .get("/api/v2/admin/audit-logs") { bearer(tokens.user(OWNER)) }
            .andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("ACCESS_DENIED") }
            }

        verify(exactly = 0) { auditLogQueryService.list(any(), any()) }
    }

    @Test
    fun `limit이 범위를 벗어나면 400이다`() {
        mockMvc
            .get("/api/v2/admin/audit-logs?limit=0") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `토큰이 없으면 401이다`() {
        mockMvc.get("/api/v2/admin/audit-logs").andExpect { status { isUnauthorized() } }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class PlatformLoaderConfig {
        @Bean
        fun platformLoader() = PlatformLoader(AuthorizationPolicy(FakeTeamMembershipReader()), AuthorizationAuditLogger())
    }

    private companion object {
        const val ADMIN = "user-a1b2c3d4e5f6"
        const val OWNER = "user-b2c3d4e5f6g7"
        const val TEAM = "team-c3d4e5f6g7h8"
        const val VM_GRN = "grn:$TEAM:vm-k3m9x2p7q4ta"
    }
}
