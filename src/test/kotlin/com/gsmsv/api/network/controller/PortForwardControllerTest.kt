package com.gsmsv.api.network.controller

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.dto.CreatePortForwardResponse
import com.gsmsv.api.network.dto.PortForwardLimits
import com.gsmsv.api.network.dto.PortForwardListResponse
import com.gsmsv.api.network.dto.PortForwardResponse
import com.gsmsv.api.network.dto.RestoreDefaultsResponse
import com.gsmsv.api.network.dto.RestoredPortForward
import com.gsmsv.api.network.service.PortForwardResourceReader
import com.gsmsv.api.network.service.PortForwardService
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.service.VmResourceReader
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant

@ApiWebMvcTest(PortForwardController::class)
class PortForwardControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var loader: ServiceResourceLoader

    @MockkBean
    private lateinit var subResourceLoader: SubResourceLoader

    @MockkBean
    private lateinit var vmReader: VmResourceReader

    @MockkBean
    private lateinit var portForwardReader: PortForwardResourceReader

    @MockkBean
    private lateinit var portForwardService: PortForwardService

    private val vm =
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

    @Test
    fun `로더를 통과한 VM의 포트포워딩 목록을 snake_case로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } returns vm
        every { portForwardService.list(vm) } returns
            PortForwardListResponse(
                items = listOf(PortForwardResponse("port-5q8w3n7z", "ssh", 20022, 22, "tcp", null, null)),
                publicHost = "vm.example.com",
                limits = PortForwardLimits(custom = 30),
            )

        mockMvc
            .get("/api/v2/vms/$GRN/port-forwards") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value("port-5q8w3n7z") }
                jsonPath("$.items[0].kind") { value("ssh") }
                jsonPath("$.items[0].external_port") { value(20022) }
                jsonPath("$.items[0].internal_port") { value(22) }
                jsonPath("$.items[0].protocol") { value("tcp") }
                // 명세상 값이 없어도 칸은 있어야 한다 (null)
                jsonPath("$.items[0].allowed_source") { value(null) }
                jsonPath("$.items[0].description") { value(null) }
                jsonPath("$.public_host") { value("vm.example.com") }
                jsonPath("$.limits.custom") { value(30) }
            }
    }

    @Test
    fun `추가하면 PORT_FORWARD 동작으로 로더를 부르고 201을 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } returns vm
        every { portForwardService.create(vm, 8080, PortForwardProtocol.UDP, "203.0.113.0/24", "개발용") } returns
            CreatePortForwardResponse("port-7m3k9p2x", 40001, 8080, "udp", "synced")

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"internal_port":8080,"protocol":"udp","allowed_source":"203.0.113.0/24","description":"개발용"}"""
            }.andExpect {
                status { isCreated() }
                jsonPath("$.id") { value("port-7m3k9p2x") }
                jsonPath("$.external_port") { value(40001) }
                jsonPath("$.internal_port") { value(8080) }
                jsonPath("$.protocol") { value("udp") }
                jsonPath("$.sync_status") { value("synced") }
            }
    }

    @Test
    fun `선택 칸이 없어도 추가할 수 있다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } returns vm
        every { portForwardService.create(vm, 8080, PortForwardProtocol.TCP, null, null) } returns
            CreatePortForwardResponse("port-7m3k9p2x", 40001, 8080, "tcp", "synced")

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"internal_port":8080,"protocol":"tcp"}"""
            }.andExpect { status { isCreated() } }
    }

    @Test
    fun `내부 포트가 범위 밖이면 400 VALIDATION_FAILED다`() {
        postInvalid("""{"internal_port":0,"protocol":"tcp"}""", "VALIDATION_FAILED")
        postInvalid("""{"internal_port":65536,"protocol":"tcp"}""", "VALIDATION_FAILED")
    }

    @Test
    fun `프로토콜이 tcp·udp가 아니면 400 VALIDATION_FAILED다`() {
        postInvalid("""{"internal_port":8080,"protocol":"TCP"}""", "VALIDATION_FAILED")
        postInvalid("""{"internal_port":8080,"protocol":"icmp"}""", "VALIDATION_FAILED")
    }

    @Test
    fun `접속 허용 출처가 IP·CIDR이 아니면 400 VALIDATION_FAILED다`() {
        postInvalid("""{"internal_port":8080,"protocol":"tcp","allowed_source":"example.com"}""", "VALIDATION_FAILED")
        postInvalid("""{"internal_port":8080,"protocol":"tcp","allowed_source":"203.0.113.0/33"}""", "VALIDATION_FAILED")
    }

    @Test
    fun `필수 칸이 빠지면 400 VALIDATION_FAILED다`() {
        postInvalid("""{"internal_port":8080}""", "VALIDATION_FAILED")
        postInvalid("""{"protocol":"tcp"}""", "VALIDATION_FAILED")
    }

    @Test
    fun `외부 포트를 직접 고르려 하면 명세에 없는 칸이라 400이다`() {
        postInvalid("""{"internal_port":8080,"protocol":"tcp","external_port":40001}""", "UNKNOWN_FIELD")
    }

    @Test
    fun `팀 일반 팀원처럼 권한이 없으면 로더의 403을 그대로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = """{"internal_port":8080,"protocol":"tcp"}"""
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("ACCESS_DENIED") }
            }
        verify(exactly = 0) { portForwardService.create(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `서비스의 오류를 명세 상태 코드로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } returns vm
        listOf(
            ErrorCode.QUOTA_EXCEEDED to 422,
            ErrorCode.NO_FREE_PORT to 503,
            ErrorCode.CONFLICT to 409,
            ErrorCode.VM_NO_INTERNAL_IP to 409,
            ErrorCode.GATEWAY_SYNC_FAILED to 502,
        ).forEach { (code, status) ->
            every { portForwardService.create(vm, 8080, PortForwardProtocol.TCP, null, null) } throws BusinessException(code)

            mockMvc
                .post("/api/v2/vms/$GRN/port-forwards") {
                    bearer(tokens.user(ME))
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"internal_port":8080,"protocol":"tcp"}"""
                }.andExpect {
                    status { isEqualTo(status) }
                    jsonPath("$.code") { value(code.name) }
                }
        }
    }

    @Test
    fun `볼 수 없는 VM은 404다`() {
        every { loader.load(UserActor(ME), GRN, Action.VIEW, vmReader) } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .get("/api/v2/vms/$GRN/port-forwards") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
    }

    @Test
    fun `GRN 형식이 틀리면 400 INVALID_GRN이다`() {
        mockMvc
            .get("/api/v2/vms/grn:$ME:vm-short/port-forwards") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_GRN") }
            }
    }

    @Test
    fun `토큰이 없으면 401이다`() {
        mockMvc.get("/api/v2/vms/$GRN/port-forwards").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `삭제하면 PORT_FORWARD 동작으로 하위 자원 로더를 부르고 204를 돌려준다`() {
        val portForward = PortForward.createDefault(PORT_ID, vm.id, PortForwardKind.SSH, 20022, 22)
        every {
            subResourceLoader.load(UserActor(ME), GRN, PORT_ID, Action.PORT_FORWARD, vmReader, portForwardReader)
        } returns LoadedSubResource(vm, portForward)
        every { portForwardService.delete(vm, portForward) } returns Unit

        mockMvc
            .delete("/api/v2/vms/$GRN/port-forwards/$PORT_ID") { bearer(tokens.user(ME)) }
            .andExpect { status { isNoContent() } }

        verify { portForwardService.delete(vm, portForward) }
    }

    @Test
    fun `없는 포트이거나 다른 VM의 포트면 로더의 404를 돌려준다`() {
        every {
            subResourceLoader.load(UserActor(ME), GRN, PORT_ID, Action.PORT_FORWARD, vmReader, portForwardReader)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)

        mockMvc
            .delete("/api/v2/vms/$GRN/port-forwards/$PORT_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("RESOURCE_NOT_FOUND") }
            }
        verify(exactly = 0) { portForwardService.delete(any(), any()) }
    }

    @Test
    fun `삭제 반영에 실패하면 502 GATEWAY_SYNC_FAILED다`() {
        val portForward = PortForward.createDefault(PORT_ID, vm.id, PortForwardKind.SSH, 20022, 22)
        every {
            subResourceLoader.load(UserActor(ME), GRN, PORT_ID, Action.PORT_FORWARD, vmReader, portForwardReader)
        } returns LoadedSubResource(vm, portForward)
        every { portForwardService.delete(vm, portForward) } throws BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)

        mockMvc
            .delete("/api/v2/vms/$GRN/port-forwards/$PORT_ID") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isBadGateway() }
                jsonPath("$.code") { value("GATEWAY_SYNC_FAILED") }
            }
    }

    @Test
    fun `기본 포트를 복원하면 PORT_FORWARD 동작으로 로더를 부르고 다시 만든 포트를 snake_case로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } returns vm
        every { portForwardService.restoreDefaults(vm) } returns
            RestoreDefaultsResponse(restored = 1, items = listOf(RestoredPortForward(PORT_ID, "ssh", 20022)))

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards/restore-defaults") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.restored") { value(1) }
                jsonPath("$.items[0].id") { value(PORT_ID) }
                jsonPath("$.items[0].kind") { value("ssh") }
                jsonPath("$.items[0].external_port") { value(20022) }
            }
    }

    @Test
    fun `빠진 기본 포트가 없으면 0건을 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } returns vm
        every { portForwardService.restoreDefaults(vm) } returns RestoreDefaultsResponse(restored = 0, items = emptyList())

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards/restore-defaults") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.restored") { value(0) }
                jsonPath("$.items") { isEmpty() }
            }
    }

    @Test
    fun `복원할 외부 포트가 충돌하면 409 CONFLICT다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } returns vm
        every { portForwardService.restoreDefaults(vm) } throws BusinessException(ErrorCode.CONFLICT)

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards/restore-defaults") { bearer(tokens.user(ME)) }
            .andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("CONFLICT") }
            }
    }

    @Test
    fun `팀 일반 팀원처럼 권한이 없으면 복원도 로더의 403을 그대로 돌려준다`() {
        every { loader.load(UserActor(ME), GRN, Action.PORT_FORWARD, vmReader) } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards/restore-defaults") { bearer(tokens.user(ME)) }
            .andExpect { status { isForbidden() } }
        verify(exactly = 0) { portForwardService.restoreDefaults(any()) }
    }

    private fun postInvalid(
        body: String,
        code: String,
    ) {
        mockMvc
            .post("/api/v2/vms/$GRN/port-forwards") {
                bearer(tokens.user(ME))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value(code) }
            }
        verify(exactly = 0) { portForwardService.create(any(), any(), any(), any(), any()) }
    }

    companion object {
        private const val ME = "user-a1b2c3d4e5f6"
        private const val GRN = "grn:$ME:vm-k3m9x2p7q4ta"
        private const val PORT_ID = "port-5q8w3n7z"
    }
}
