package com.gsmsv.api.vm.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.CreatedByResponse
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.OwnerResponse
import com.gsmsv.api.network.dto.FirewallRuleResponse
import com.gsmsv.api.network.dto.PortForwardResponse
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.dto.OperationRefResponse
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPowerAction
import com.gsmsv.api.vm.dto.CreatedVmResource
import com.gsmsv.api.vm.dto.ExtendVmResponse
import com.gsmsv.api.vm.dto.ResizeVmRequest
import com.gsmsv.api.vm.dto.UpdateVmRequest
import com.gsmsv.api.vm.dto.UpdateVmResponse
import com.gsmsv.api.vm.dto.VmDetailResponse
import com.gsmsv.api.vm.dto.VmMetricPointResponse
import com.gsmsv.api.vm.dto.VmMetricsResponse
import com.gsmsv.api.vm.dto.VmSpecResponse
import com.gsmsv.api.vm.dto.VmSshResponse
import com.gsmsv.api.vm.dto.VmSummaryResponse
import com.gsmsv.api.vm.service.VmDeletionService
import com.gsmsv.api.vm.service.VmManageService
import com.gsmsv.api.vm.service.VmMetricsService
import com.gsmsv.api.vm.service.VmPowerService
import com.gsmsv.api.vm.service.VmQueryService
import com.gsmsv.api.vm.service.VmResizeService
import com.gsmsv.api.vm.service.VmResourceReader
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.time.Instant

@ApiWebMvcTest(VmController::class)
class VmControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean private lateinit var loader: ServiceResourceLoader

    @MockkBean private lateinit var vmReader: VmResourceReader

    @MockkBean private lateinit var queries: VmQueryService

    @MockkBean private lateinit var metrics: VmMetricsService

    @MockkBean private lateinit var manage: VmManageService

    @MockkBean private lateinit var powers: VmPowerService

    @MockkBean private lateinit var resizes: VmResizeService

    @MockkBean private lateinit var deletions: VmDeletionService

    @Test
    fun `목록은 owner를 해석해 넘기고 null 칸도 snake_case로 내보낸다`() {
        every { queries.list(UserActor(ME), Owner.User(ME), any()) } returns CursorPage(listOf(summary()), null)

        mockMvc.get("/api/v2/vms?owner=me") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].power_state") { value("unknown") }
            jsonPath("$.items[0].usage") { value(null) }
            jsonPath("$.items[0].internal_ip") { value(null) }
            jsonPath("$.items[0].spec.ram_gb") { value(4) }
            jsonPath("$.next_cursor") { value(null) }
        }
        mockMvc.get("/api/v2/vms").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `owner 없이는 전부, 팀 id면 그 팀으로 좁힌다`() {
        every { queries.list(UserActor(ME), any(), any()) } returns CursorPage(emptyList(), null)

        mockMvc.get("/api/v2/vms") { bearer(tokens.user(ME)) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v2/vms?owner=$TEAM_ID") { bearer(tokens.user(ME)) }.andExpect { status { isOk() } }

        verify { queries.list(UserActor(ME), null, any()) }
        verify { queries.list(UserActor(ME), Owner.Team(TEAM_ID), any()) }
    }

    @Test
    fun `owner 형식이 틀리면 400이다`() {
        mockMvc.get("/api/v2/vms?owner=team-bad") { bearer(tokens.user(ME)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_RESOURCE_ID") }
        }
    }

    @Test
    fun `잘못된 GRN은 400이고 보이지 않는 VM은 404다`() {
        mockMvc.get("/api/v2/vms/grn:$ME:vm-short") { bearer(tokens.user(ME)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_GRN") }
        }
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        mockMvc.get("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
        }
    }

    @Test
    fun `상세는 로더를 통과한 VM으로만 만든다`() {
        val vm =
            Vm.create(
                id = "vm-k3m9x2p7q4ta",
                name = "테스트 VM",
                purpose = null,
                owner = Owner.User(ME),
                image = "ubuntu-24.04",
                vcpu = 2,
                ramGb = 4,
                ssdGb = 20,
                initialUsername = "ubuntu",
                initialPasswordEncrypted = "encrypted",
                createdBy = ME,
                expiresAt = Instant.parse("2027-01-01T00:00:00Z"),
            )
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { queries.get(UserActor(ME), vm) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc.get("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect { status { isNotFound() } }

        verify(exactly = 1) { queries.get(UserActor(ME), vm) }
    }

    @Test
    fun `상세의 created_by는 객체이고 만든 사람을 보일 수 없으면 null로 나간다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { queries.get(UserActor(ME), vm) } returnsMany listOf(detail(), detail(createdBy = null))

        mockMvc.get("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.created_by.name") { value("홍길동") }
            jsonPath("$.created_by.id") { doesNotExist() }
        }
        mockMvc.get("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            content { string(containsString(""""created_by":null""")) }
        }
    }

    @Test
    fun `상세는 ssh와 하위 자원을 명세의 snake_case 칸으로 내보낸다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { queries.get(UserActor(ME), vm) } returns
            detail(
                ssh = VmSshResponse("ubuntu", "vm.example.com", 20022, "ssh ubuntu@vm.example.com -p 20022"),
                portForwards = listOf(PortForwardResponse("port-5q8w3n7z", "ssh", 20022, 22, "tcp", null, null)),
                firewallRules = listOf(FirewallRuleResponse("fwrule-7s2y5q9b", "accept", "in", "tcp", null, null)),
            )

        mockMvc.get("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.ssh.length()") { value(4) }
            jsonPath("$.ssh.user") { value("ubuntu") }
            jsonPath("$.ssh.host") { value("vm.example.com") }
            jsonPath("$.ssh.port") { value(20022) }
            jsonPath("$.ssh.command") { value("ssh ubuntu@vm.example.com -p 20022") }
            jsonPath("$.port_forwards[0].length()") { value(7) }
            jsonPath("$.port_forwards[0].id") { value("port-5q8w3n7z") }
            jsonPath("$.port_forwards[0].kind") { value("ssh") }
            jsonPath("$.port_forwards[0].external_port") { value(20022) }
            jsonPath("$.port_forwards[0].internal_port") { value(22) }
            jsonPath("$.port_forwards[0].protocol") { value("tcp") }
            jsonPath("$.port_forwards[0].allowed_source") { value(null) }
            jsonPath("$.port_forwards[0].description") { value(null) }
            jsonPath("$.firewall_rules[0].length()") { value(6) }
            jsonPath("$.firewall_rules[0].id") { value("fwrule-7s2y5q9b") }
            jsonPath("$.firewall_rules[0].action") { value("accept") }
            jsonPath("$.firewall_rules[0].direction") { value("in") }
            jsonPath("$.firewall_rules[0].protocol") { value("tcp") }
            jsonPath("$.firewall_rules[0].dport") { value(null) }
            jsonPath("$.firewall_rules[0].source") { value(null) }
            jsonPath("$.auto_snapshot") { value(false) }
            jsonPath("$.snapshots.length()") { value(0) }
        }
    }

    @Test
    fun `상세는 SSH 포트포워딩이 없으면 ssh 칸을 빼지 않고 null로 내보낸다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { queries.get(UserActor(ME), vm) } returns detail()

        mockMvc.get("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.ssh") { value(null) }
            jsonPath("$.port_forwards.length()") { value(0) }
            jsonPath("$.firewall_rules.length()") { value(0) }
        }
    }

    @Test
    fun `사용량 그래프는 로더를 통과한 VM과 period로 만들고 null 칸도 snake_case로 내보낸다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { metrics.get(vm, "day") } returns
            VmMetricsResponse(
                period = "day",
                points =
                    listOf(
                        VmMetricPointResponse(Instant.parse("2026-11-24T09:00:00Z"), 3.1, 1650.0, 12000.0, 8000.0, 0.0, 4096.0),
                        VmMetricPointResponse(Instant.parse("2026-11-24T09:30:00Z"), null, null, null, null, null, null),
                    ),
            )

        mockMvc.get("/api/v2/vms/$GRN/metrics?period=day") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.period") { value("day") }
            jsonPath("$.points[0].at") { value("2026-11-24T09:00:00Z") }
            jsonPath("$.points[0].cpu_percent") { value(3.1) }
            jsonPath("$.points[0].memory_mb") { value(1650.0) }
            jsonPath("$.points[0].net_in_bytes_per_sec") { value(12000.0) }
            jsonPath("$.points[0].net_out_bytes_per_sec") { value(8000.0) }
            jsonPath("$.points[0].disk_read_bytes_per_sec") { value(0.0) }
            jsonPath("$.points[0].disk_write_bytes_per_sec") { value(4096.0) }
            jsonPath("$.points[1].cpu_percent") { value(null) }
        }
        mockMvc.get("/api/v2/vms/$GRN/metrics").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `사용량 그래프는 period가 없으면 null로 넘기고 서비스 오류를 그대로 돌려준다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { metrics.get(vm, null) } throws BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        every { metrics.get(vm, "week") } throws BusinessException(ErrorCode.VALIDATION_FAILED)

        mockMvc.get("/api/v2/vms/$GRN/metrics") { bearer(tokens.user(ME)) }.andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.code") { value("UPSTREAM_UNAVAILABLE") }
        }
        mockMvc.get("/api/v2/vms/$GRN/metrics?period=week") { bearer(tokens.user(ME)) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("VALIDATION_FAILED") }
        }
    }

    @Test
    fun `사용량 그래프는 보이지 않는 VM이면 지표를 묻지 않고 404다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc.get("/api/v2/vms/$GRN/metrics?period=week") { bearer(tokens.user(ME)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
        }
        verify(exactly = 0) { metrics.get(any(), any()) }
    }

    @Test
    fun `수정은 UPDATE로 로더를 통과한 VM에 보낸 칸만 넘기고 모르는 칸은 400이다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.UPDATE, vmReader) } returns vm
        every { manage.update(vm, UpdateVmRequest(name = "새 이름")) } returns UpdateVmResponse(GRN, "새 이름", null)

        mockMvc
            .patch("/api/v2/vms/$GRN") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"name":"새 이름"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.grn") { value(GRN) }
                jsonPath("$.name") { value("새 이름") }
                jsonPath("$.purpose") { value(null) }
            }
        mockMvc
            .patch("/api/v2/vms/$GRN") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"image":"debian-13"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("UNKNOWN_FIELD") }
            }
    }

    @Test
    fun `전원 제어는 POWER로 로더를 통과한 뒤 동작을 넘기고 202를 돌려준다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.POWER, vmReader) } returns vm
        every { powers.power(UserActor(ME), vm, VmPowerAction.REBOOT) } returns accepted("vm.power", "active")

        mockMvc
            .post("/api/v2/vms/$GRN/power") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"action":"reboot"}"""
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.type") { value("vm.power") }
                jsonPath("$.resource.grn") { value(GRN) }
            }
    }

    @Test
    fun `전원 동작이 네 가지가 아니면 로더를 부르지 않고 400이다`() {
        mockMvc
            .post("/api/v2/vms/$GRN/power") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"action":"suspend"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
        verify(exactly = 0) { loader.load(any(), any(), any(), vmReader) }
    }

    @Test
    fun `일반 팀원의 전원 제어는 로더의 403을 그대로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.POWER, vmReader) } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .post("/api/v2/vms/$GRN/power") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"action":"stop"}"""
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("ACCESS_DENIED") }
            }
        verify(exactly = 0) { powers.power(any(), any(), any()) }
    }

    @Test
    fun `연장은 EXTEND로 로더를 통과한 VM의 새 만료일과 이전 만료일을 돌려준다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.EXTEND, vmReader) } returns vm
        every { manage.extend(vm) } returns
            ExtendVmResponse(Instant.parse("2027-01-15T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z"))

        mockMvc.post("/api/v2/vms/$GRN/extend") { bearer(tokens.user(ME)) }.andExpect {
            status { isOk() }
            jsonPath("$.expires_at") { value("2027-01-15T00:00:00Z") }
            jsonPath("$.previous_expires_at") { value("2027-01-01T00:00:00Z") }
        }
    }

    @Test
    fun `사양 변경은 RESIZE로 로더를 통과한 VM에 넘기고 1보다 작은 값은 400이다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.RESIZE, vmReader) } returns vm
        every { resizes.resize(UserActor(ME), vm, ResizeVmRequest(ramGb = 8)) } returns accepted("vm.resize", "active")

        mockMvc
            .patch("/api/v2/vms/$GRN/spec") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"ram_gb":8}"""
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.type") { value("vm.resize") }
            }
        mockMvc
            .patch("/api/v2/vms/$GRN/spec") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"ssd_gb":0}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `삭제는 DELETE로 로더를 통과한 뒤 확인 헤더를 그대로 넘긴다`() {
        val vm = vm()
        every { loader.load(UserActor(ME), GRN, Action.DELETE, vmReader) } returns vm
        every { deletions.beginDeletion(UserActor(ME), vm, ENCODED_NAME) } returns accepted("vm.delete", "deleting")

        mockMvc
            .delete("/api/v2/vms/$GRN") {
                bearer(tokens.user(ME))
                header("X-Confirm-Name", ENCODED_NAME)
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.type") { value("vm.delete") }
                jsonPath("$.resource.status") { value("deleting") }
            }
    }

    @Test
    fun `볼 수 없는 VM은 확인 헤더를 보기 전에 404다`() {
        every { loader.load(UserActor(ME), GRN, Action.DELETE, vmReader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc.delete("/api/v2/vms/$GRN") { bearer(tokens.user(ME)) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
        }
        verify(exactly = 0) { deletions.beginDeletion(any(), any(), any()) }
    }

    private fun accepted(
        type: String,
        status: String,
    ) = OperationAcceptedResponse(
        OperationRefResponse(id = "op-7w8k9q0p1a2s", type = type, status = "queued", stage = "queued"),
        CreatedVmResource(GRN, status),
    )

    private fun vm() =
        Vm.create(
            id = "vm-k3m9x2p7q4ta",
            name = "테스트 VM",
            purpose = null,
            owner = Owner.User(ME),
            image = "ubuntu-24.04",
            vcpu = 2,
            ramGb = 4,
            ssdGb = 20,
            initialUsername = "ubuntu",
            initialPasswordEncrypted = "encrypted",
            createdBy = ME,
            expiresAt = Instant.parse("2027-01-01T00:00:00Z"),
        )

    private fun summary() =
        VmSummaryResponse(
            grn = GRN,
            id = "vm-k3m9x2p7q4ta",
            name = "테스트 VM",
            owner = OwnerResponse.of(Owner.User(ME), "홍길동"),
            status = "creating",
            powerState = "unknown",
            image = "ubuntu-24.04",
            spec = VmSpecResponse(vcpu = 2, ramGb = 4, ssdGb = 20),
            usage = null,
            internalIp = null,
            purpose = null,
            createdAt = Instant.parse("2026-11-01T00:00:00Z"),
            expiresAt = Instant.parse("2027-01-01T00:00:00Z"),
            permissions = mapOf("delete" to true, "power" to true, "extend" to true),
        )

    private fun detail(
        ssh: VmSshResponse? = null,
        portForwards: List<PortForwardResponse> = emptyList(),
        firewallRules: List<FirewallRuleResponse> = emptyList(),
        createdBy: CreatedByResponse? = CreatedByResponse("홍길동"),
    ) = VmDetailResponse(
        grn = GRN,
        id = "vm-k3m9x2p7q4ta",
        name = "테스트 VM",
        owner = OwnerResponse.of(Owner.User(ME), "홍길동"),
        status = "active",
        powerState = "unknown",
        image = "ubuntu-24.04",
        spec = VmSpecResponse(vcpu = 2, ramGb = 4, ssdGb = 20),
        usage = null,
        internalIp = null,
        purpose = null,
        initialized = true,
        restartRequired = false,
        ssh = ssh,
        autoSnapshot = false,
        snapshots = emptyList(),
        portForwards = portForwards,
        domains = emptyList(),
        firewallRules = firewallRules,
        createdBy = createdBy,
        createdAt = Instant.parse("2026-11-01T00:00:00Z"),
        updatedAt = Instant.parse("2026-11-01T00:00:00Z"),
        expiresAt = Instant.parse("2027-01-01T00:00:00Z"),
        permissions = mapOf("view" to true),
    )

    companion object {
        private const val ME = "user-a1b2c3d4e5f6"
        private const val TEAM_ID = "team-4p8w2k9m1xza"
        private const val GRN = "grn:$ME:vm-k3m9x2p7q4ta"

        // "테스트 VM"을 퍼센트 인코딩한 값
        private const val ENCODED_NAME = "%ED%85%8C%EC%8A%A4%ED%8A%B8%20VM"
    }
}
