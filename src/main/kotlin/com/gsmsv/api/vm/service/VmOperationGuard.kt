package com.gsmsv.api.vm.service

import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.repository.VmOperationLock
import com.gsmsv.api.vm.repository.VmRepository
import org.springframework.stereotype.Component

/**
 * VM에 작업을 접수하기 전에 부른다. 같은 VM의 작업 접수를 한 줄로 세우고, 로더가 읽은 [Vm]이 아직 최신인지 확인한다.
 *
 * 로더가 읽은 [Vm]은 트랜잭션 밖에서 읽은 값이라 그 사이 다른 요청·폴러가 상태를 바꿨을 수 있다.
 * 잠근 뒤 버전을 맞춰 보지 않으면 이미 지워진 VM에 전원 작업을 맡기는 식으로 낡은 상태로 판단한다.
 */
@Component
class VmOperationGuard(
    private val operationLock: VmOperationLock,
    private val vmRepository: VmRepository,
) {
    /**
     * 트랜잭션 안에서 부른다. 잠금은 트랜잭션이 끝날 때 풀린다.
     *
     * @throws org.springframework.orm.ObjectOptimisticLockingFailureException 로더가 읽은 뒤 VM이 바뀌었으면 (409 `CONFLICT`)
     */
    fun lock(vm: Vm) {
        operationLock.lock(vm.id)
        // 분리된 엔티티를 병합할 때 Hibernate가 버전을 비교한다. 바뀐 칸이 없으면 UPDATE는 나가지 않는다
        vmRepository.saveAndFlush(vm)
    }
}
