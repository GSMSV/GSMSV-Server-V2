package com.gsmsv.api.monitoring.controller

import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.FakeTeamMembershipReader
import com.gsmsv.api.global.authorization.PlatformLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.monitoring.dto.AllocationResponse
import com.gsmsv.api.monitoring.dto.InfraNodeAllocationResponse
import com.gsmsv.api.monitoring.dto.InfraNodeResponse
import com.gsmsv.api.monitoring.dto.InfraNodeUsageResponse
import com.gsmsv.api.monitoring.dto.NodeVmResponse
import com.gsmsv.api.monitoring.service.AdminInfraService
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@ApiWebMvcTest(AdminInfraController::class)
@Import(AdminInfraControllerTest.PlatformLoaderConfig::class)
class AdminInfraControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var adminInfraService: AdminInfraService

    @Test
    fun `관리자에게 노드 현황을 snake_case 칸으로 주고 오프라인 노드의 null 칸도 넣는다`() {
        every { adminInfraService.listNodes() } returns
            listOf(
                InfraNodeResponse(
                    node = "node-a",
                    online = true,
                    usage = InfraNodeUsageResponse(23.5, 60.0, 128.0, 1_209_600),
                    allocation =
                        InfraNodeAllocationResponse(
                            AllocationResponse(10, 28L),
                            AllocationResponse(16, 120.0),
                            AllocationResponse(200, 700L),
                        ),
                    cloneQueueLength = 2,
                ),
                InfraNodeResponse(
                    node = "node-b",
                    online = false,
                    usage = null,
                    allocation =
                        InfraNodeAllocationResponse(
                            AllocationResponse(2, null),
                            AllocationResponse(4, null),
                            AllocationResponse(20, null),
                        ),
                    cloneQueueLength = 0,
                ),
            )

        mockMvc
            .get("/api/v2/admin/infra/nodes") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].node") { value("node-a") }
                jsonPath("$.items[0].usage.cpu_percent") { value(23.5) }
                jsonPath("$.items[0].usage.memory_used_gb") { value(60.0) }
                jsonPath("$.items[0].usage.memory_total_gb") { value(128.0) }
                jsonPath("$.items[0].usage.uptime_sec") { value(1_209_600) }
                jsonPath("$.items[0].allocation.vcpu.allocated") { value(10) }
                jsonPath("$.items[0].allocation.vcpu.allocatable") { value(28) }
                jsonPath("$.items[0].allocation.ram_gb.allocatable") { value(120.0) }
                jsonPath("$.items[0].allocation.ssd_gb.allocatable") { value(700) }
                jsonPath("$.items[0].clone_queue_length") { value(2) }
                jsonPath("$.items[1].online") { value(false) }
                jsonPath("$.items[1].usage") { value(null) }
                jsonPath("$.items[1].allocation.ram_gb.allocated") { value(4) }
                jsonPath("$.items[1].allocation.ram_gb.allocatable") { value(null) }
            }
    }

    @Test
    fun `관리자에게 노드별 VM 목록을 준다`() {
        every { adminInfraService.listNodeVms(AdminActor(ADMIN), "node-a") } returns
            listOf(
                NodeVmResponse(101, "vm-k3m9x2p7q4ta", "managed", "grn:$OWNER:vm-k3m9x2p7q4ta"),
                NodeVmResponse(150, "monitoring", "unmanaged", null),
            )

        mockMvc
            .get("/api/v2/admin/infra/nodes/node-a/vms") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].vmid") { value(101) }
                jsonPath("$.items[0].proxmox_name") { value("vm-k3m9x2p7q4ta") }
                jsonPath("$.items[0].classification") { value("managed") }
                jsonPath("$.items[0].grn") { value("grn:$OWNER:vm-k3m9x2p7q4ta") }
                jsonPath("$.items[1].grn") { value(null) }
            }
    }

    @Test
    fun `없는 노드는 404 RESOURCE_NOT_FOUND다`() {
        every { adminInfraService.listNodeVms(any(), "node-x") } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/admin/infra/nodes/node-x/vms") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `그 노드가 응답하지 않으면 503 UPSTREAM_UNAVAILABLE이다`() {
        every { adminInfraService.listNodeVms(any(), "node-a") } throws BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)

        mockMvc
            .get("/api/v2/admin/infra/nodes/node-a/vms") { bearer(tokens.admin(ADMIN)) }
            .andExpect {
                status { isServiceUnavailable() }
                jsonPath("$.code") { value("UPSTREAM_UNAVAILABLE") }
            }
    }

    @Test
    fun `관리자가 아니면 두 API 모두 403이고 Infra를 부르지 않는다`() {
        listOf("/api/v2/admin/infra/nodes", "/api/v2/admin/infra/nodes/node-a/vms").forEach { path ->
            mockMvc
                .get(path) { bearer(tokens.user(OWNER)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.code") { value("ACCESS_DENIED") }
                }
        }

        verify(exactly = 0) { adminInfraService.listNodes() }
        verify(exactly = 0) { adminInfraService.listNodeVms(any(), any()) }
    }

    @Test
    fun `토큰이 없으면 401이다`() {
        mockMvc.get("/api/v2/admin/infra/nodes").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v2/admin/infra/nodes/node-a/vms").andExpect { status { isUnauthorized() } }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class PlatformLoaderConfig {
        @Bean
        fun platformLoader() = PlatformLoader(AuthorizationPolicy(FakeTeamMembershipReader()), AuthorizationAuditLogger())
    }

    private companion object {
        const val ADMIN = "user-a1b2c3d4e5f6"
        const val OWNER = "user-b2c3d4e5f6g7"
    }
}
