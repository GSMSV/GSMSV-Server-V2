package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.dto.UpdateVmRequest
import com.gsmsv.api.vm.repository.VmRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals

class VmManageServiceTest {
    private val vmRepository = mockk<VmRepository> { every { saveAndFlush(any<Vm>()) } answers { firstArg() } }
    private val service = VmManageService(vmRepository, Clock.fixed(NOW, ZoneOffset.UTC))

    @Test
    fun `수정은 보낸 칸만 공백을 빼고 바꾼다`() {
        val vm = activeVm()

        val response = service.update(vm, UpdateVmRequest(purpose = "  배포 서버  "))

        assertEquals("내 서버", response.name)
        assertEquals("배포 서버", response.purpose)
        assertEquals("grn:$USER_ID:${vm.id}", response.grn)
        verify { vmRepository.saveAndFlush(vm) }
    }

    @Test
    fun `수정할 칸이 없거나 길이가 맞지 않으면 400이다`() {
        val vm = activeVm()

        val empty = assertThrows<BusinessException> { service.update(vm, UpdateVmRequest()) }
        val blank = assertThrows<BusinessException> { service.update(vm, UpdateVmRequest(name = "   ")) }
        val long = assertThrows<BusinessException> { service.update(vm, UpdateVmRequest(name = "가".repeat(41))) }

        listOf(empty, blank, long).forEach { assertEquals(ErrorCode.VALIDATION_FAILED, it.errorCode) }
        verify(exactly = 0) { vmRepository.saveAndFlush(any<Vm>()) }
    }

    @Test
    fun `삭제 중인 VM은 수정할 수 없다`() {
        val vm = activeVm().apply { startDeleting() }

        val error = assertThrows<BusinessException> { service.update(vm, UpdateVmRequest(name = "새 이름")) }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
    }

    @Test
    fun `연장은 만료 7일 전부터 지금 만료일에 14일을 더한다`() {
        val expiresAt = NOW.plus(Duration.ofDays(5))
        val vm = activeVm(expiresAt)

        val response = service.extend(vm)

        assertEquals(expiresAt.plus(Duration.ofDays(14)), response.expiresAt)
        assertEquals(expiresAt, response.previousExpiresAt)
        verify { vmRepository.saveAndFlush(vm) }
    }

    @Test
    fun `정지 중에 연장하면 지금부터 14일이 되고 사용 중으로 돌아간다`() {
        val vm = activeVm(NOW.minus(Duration.ofDays(2))).apply { suspend() }

        val response = service.extend(vm)

        assertEquals(NOW.plus(Duration.ofDays(14)), response.expiresAt)
        assertEquals(VmStatus.ACTIVE, vm.status)
    }

    @Test
    fun `만료까지 7일보다 많이 남았으면 연장할 수 있는 시각을 알려 준다`() {
        // 팀 VM의 첫 달처럼 만료가 31일 남은 경우
        val expiresAt = NOW.plus(Duration.ofDays(31))
        val vm = activeVm(expiresAt)

        val error = assertThrows<BusinessException> { service.extend(vm) }

        assertEquals(ErrorCode.EXTENSION_NOT_YET_AVAILABLE, error.errorCode)
        assertEquals(mapOf("available_from" to expiresAt.minus(Duration.ofDays(7))), error.details)
        assertEquals(expiresAt, vm.expiresAt)
    }

    @Test
    fun `사용 중이나 정지가 아니면 연장할 수 없다`() {
        val creating = newVm(NOW)
        val deleting = activeVm(NOW).apply { startDeleting() }

        listOf(creating, deleting).forEach {
            assertEquals(ErrorCode.CONFLICT, assertThrows<BusinessException> { service.extend(it) }.errorCode)
        }
    }

    private fun activeVm(expiresAt: Instant = NOW.plus(Duration.ofDays(3))) = newVm(expiresAt).apply { markActive("192.0.2.5") }

    private fun newVm(expiresAt: Instant) =
        Vm.create(
            id = "vm-k3m9x2p7q4ta",
            name = "내 서버",
            purpose = "개발",
            owner = Owner.User(USER_ID),
            image = "ubuntu-24.04",
            vcpu = 2,
            ramGb = 4,
            ssdGb = 20,
            initialUsername = "ubuntu",
            initialPasswordEncrypted = "encrypted",
            createdBy = USER_ID,
            expiresAt = expiresAt,
        )

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
