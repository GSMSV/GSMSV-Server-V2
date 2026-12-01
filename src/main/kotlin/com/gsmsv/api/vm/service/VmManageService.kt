package com.gsmsv.api.vm.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.dto.ExtendVmResponse
import com.gsmsv.api.vm.dto.UpdateVmRequest
import com.gsmsv.api.vm.dto.UpdateVmResponse
import com.gsmsv.api.vm.repository.VmRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

/**
 * 가상화 서버를 부르지 않고 바로 끝나는 VM 관리: 이름·사용 목적 수정(4.9), 사용 기간 연장(4.11).
 * 모두 로더를 통과한 [Vm]을 받는다.
 */
@Service
class VmManageService(
    private val vmRepository: VmRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * 보낸 칸만 바꾼다. 앞뒤 공백을 뺀 값으로 저장한다.
     *
     * @throws BusinessException 둘 다 없거나 길이가 맞지 않으면 400 `VALIDATION_FAILED`, 삭제 중이면 409 `CONFLICT`
     */
    @Transactional
    fun update(
        vm: Vm,
        request: UpdateVmRequest,
    ): UpdateVmResponse {
        val name = request.name?.trim()
        val purpose = request.purpose?.trim()
        if (name == null && purpose == null) throw VmRules.fieldError("name", "이름이나 사용 목적 중 하나는 보내야 합니다.")
        VmRules.requireText(name, purpose)
        if (vm.status == VmStatus.DELETING || vm.status == VmStatus.DELETED) throw BusinessException(ErrorCode.CONFLICT)

        name?.let(vm::rename)
        purpose?.let(vm::changePurpose)
        vmRepository.saveAndFlush(vm)
        return UpdateVmResponse(GrnParser.format(vm.owner.id, vm.id), vm.name, vm.purpose)
    }

    /**
     * 만료 7일 전부터 14일씩 늘린다 (Contracts-V2 기능 정책 8번). 기준점은 "지금"과 지금 만료일 중 늦은 쪽이다.
     * 정지(유예) 중이면 사용 중으로 돌아간다. 전원은 켜지 않는다.
     * 팀 VM과 관리자 개인 VM은 처음 만료일이 생성 + 31일이라 첫 24일은 저절로 `EXTENSION_NOT_YET_AVAILABLE`이다.
     *
     * @throws BusinessException 사용 중·정지가 아니면 409 `CONFLICT`, 아직 시기가 아니면 409 `EXTENSION_NOT_YET_AVAILABLE`
     *   (`details.available_from`)
     */
    @Transactional
    fun extend(vm: Vm): ExtendVmResponse {
        if (vm.status != VmStatus.ACTIVE && vm.status != VmStatus.SUSPENDED) throw BusinessException(ErrorCode.CONFLICT)

        val now = clock.instant()
        val availableFrom = vm.expiresAt.minus(EXTEND_WINDOW)
        if (now.isBefore(availableFrom)) {
            throw BusinessException(ErrorCode.EXTENSION_NOT_YET_AVAILABLE, details = mapOf("available_from" to availableFrom))
        }

        val previous = vm.expiresAt
        val base = if (now.isAfter(previous)) now else previous
        // DB 정밀도(마이크로초)에 맞춰 잘라 응답과 이후 조회 값을 같게 한다
        vm.extend(base.plus(EXTEND_LENGTH).truncatedTo(ChronoUnit.MICROS))
        vmRepository.saveAndFlush(vm)
        return ExtendVmResponse(expiresAt = vm.expiresAt, previousExpiresAt = previous)
    }

    private companion object {
        // Contracts-V2 policies/feature-policies.md 8번. DB 연장(DatabaseManageService)과 같은 값이다
        val EXTEND_WINDOW: Duration = Duration.ofDays(7)
        val EXTEND_LENGTH: Duration = Duration.ofDays(14)
    }
}
