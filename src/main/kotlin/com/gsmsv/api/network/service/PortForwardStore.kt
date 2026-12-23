package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.service.VmService
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import kotlin.random.Random

/**
 * VM 하나의 포트 집합 원하는 상태. [internalIp]가 null이면 보내지 않는다.
 * 내부 IP가 없으면 게이트웨이에 올라간 룰도 없고, 삭제 중인 VM은 룰을 이미 회수해서 남은 집합을 보내면 룰이 되살아난다
 */
data class PortState(
    val internalIp: String?,
    val portForwards: List<PortForward>,
)

/** 저장한 포트와, 그 포트가 든 VM의 포트 집합 전체 */
data class AddedPortForwards(
    val added: List<PortForward>,
    val state: PortState,
)

/**
 * 포트포워딩의 DB 쪽 작업. 트랜잭션마다 짧게 끝내고, Infra 호출은 [PortForwardService]가 트랜잭션 밖에서 한다
 * (내부 API 공통 규약 7장: DB 트랜잭션 안에서 Infra를 부르지 않는다).
 *
 * 포트를 바꾸거나 보낼 상태를 읽는 메서드는 그 VM의 포트 차례를 쥔 채 부른다
 */
@Service
class PortForwardStore(
    private val repository: PortForwardRepository,
    private val vmService: VmService,
    private val properties: PortForwardProperties,
    private val defaultPortPolicy: DefaultPortPolicy,
) {
    @Transactional(readOnly = true)
    fun list(vmId: String): List<PortForward> = repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vmId)

    /**
     * 커스텀 범위에서 빈 외부 포트를 골라 저장한다.
     *
     * @throws BusinessException 차례를 기다리는 사이 VM 삭제가 시작됐거나 다른 요청과 같은 외부 포트를 골랐으면 409 `CONFLICT`,
     *   커스텀 한도를 넘으면 422 `QUOTA_EXCEEDED`, 빈 외부 포트가 없으면 503 `NO_FREE_PORT`
     */
    @Transactional
    fun addCustom(
        vm: Vm,
        internalPort: Int,
        protocol: PortForwardProtocol,
        allowedSource: String?,
        description: String?,
    ): AddedPortForwards {
        requireReachable(vm.id)
        val used = repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM)
        if (used >= properties.customLimit) {
            throw BusinessException(
                ErrorCode.QUOTA_EXCEEDED,
                details = mapOf("limit" to properties.customLimit, "used" to used.toInt()),
            )
        }
        val portForward =
            PortForward.createCustom(
                id = IdGenerator.subResourceId(SubResourceType.PORT_FORWARD),
                vmId = vm.id,
                externalPort = pickFreeExternalPort(),
                internalPort = internalPort,
                protocol = protocol,
                allowedSource = allowedSource,
                description = description,
            )
        // 다른 VM의 요청이 같은 번호를 먼저 잡았으면 명세대로 409로 알려 다시 시도하게 한다
        val saved = externalPortConflictAs409 { repository.saveAndFlush(portForward) }
        return AddedPortForwards(listOf(saved), stateOf(vm.id))
    }

    /**
     * 기본 포트 3종 중 빠진 것만 저장한다. 빠진 게 없으면 [AddedPortForwards.added]가 비어 있다.
     *
     * @throws BusinessException 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`, VM이 가동 중이 아니거나 차례를 기다리는 사이
     *   삭제가 시작됐으면 409 `CONFLICT`, 계산한 외부 포트가 다른 포트와 겹치면 409 `CONFLICT`
     */
    @Transactional
    fun addMissingDefaults(vm: Vm): AddedPortForwards {
        val present = repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).map { it.kind }.toSet()
        val missing = DEFAULT_KINDS.filterNot { it in present }
        if (missing.isEmpty()) return AddedPortForwards(emptyList(), stateOf(vm.id))

        if (vm.internalIp == null) throw BusinessException(ErrorCode.VM_NO_INTERNAL_IP)
        // 추가(5.7)와 같은 이유로 가동 중이 아닌 VM 앞으로는 외부 포트를 열지 않는다
        if (vm.status != VmStatus.ACTIVE) throw BusinessException(ErrorCode.CONFLICT)
        requireReachable(vm.id)

        val defaults =
            defaultPortPolicy.allocate(vm, missing).map {
                PortForward.createDefault(
                    id = IdGenerator.subResourceId(SubResourceType.PORT_FORWARD),
                    vmId = vm.id,
                    kind = it.kind,
                    externalPort = it.externalPort,
                    internalPort = it.internalPort,
                )
            }
        val saved = externalPortConflictAs409 { repository.saveAllAndFlush(defaults) }
        return AddedPortForwards(saved, stateOf(vm.id))
    }

    /** 반영에 실패했을 때 이번에 저장한 포트만 지운다. 다른 포트는 건드리지 않는다 */
    @Transactional
    fun revertAdd(added: AddedPortForwards) {
        repository.deleteAllById(added.added.map { it.id })
    }

    /** 지금 DB의 원하는 상태. [excludingId]를 넘기면 그 포트를 뺀다 (지우기 전에 Infra에 먼저 보낼 상태) */
    @Transactional(readOnly = true)
    fun state(
        vmId: String,
        excludingId: String? = null,
    ): PortState {
        val state = stateOf(vmId)
        return state.copy(portForwards = state.portForwards.filter { it.id != excludingId })
    }

    @Transactional
    fun markSynced(
        vmId: String,
        state: PortState,
    ) {
        val ids = state.portForwards.map { it.id }.toSet()
        repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vmId).filter { it.id in ids }.forEach { it.markSynced() }
    }

    @Transactional
    fun delete(portForwardId: String) {
        repository.deleteById(portForwardId)
    }

    @Transactional
    fun removeAll(vmId: String) {
        repository.deleteAllByVmId(vmId)
    }

    private fun stateOf(vmId: String) =
        PortState(
            internalIp = vmService.internalIpsOf(setOf(vmId))[vmId],
            portForwards = repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vmId),
        )

    // 로더가 읽은 VM은 차례를 기다리기 전의 값이다. 그사이 삭제가 시작돼 룰을 회수했으면 새로 열지 않는다
    private fun requireReachable(vmId: String) {
        if (vmId !in vmService.internalIpsOf(setOf(vmId))) throw BusinessException(ErrorCode.CONFLICT)
    }

    // 커스텀 범위에서 무작위 후보를 한 번에 뽑고, 쓰는 번호를 한 번만 조회해 빼고 고른다
    private fun pickFreeExternalPort(): Int {
        val range = properties.customPortRange
        val candidates =
            List(MAX_PICK_ATTEMPTS) { Random.nextInt(range.first, range.last + 1) }
                .distinct()
                .filterNot { it in properties.excludedPorts }
        if (candidates.isEmpty()) throw BusinessException(ErrorCode.NO_FREE_PORT)
        val used = repository.findUsedExternalPorts(candidates).toSet()
        return candidates.firstOrNull { it !in used } ?: throw BusinessException(ErrorCode.NO_FREE_PORT)
    }

    private fun <T> externalPortConflictAs409(save: () -> T): T =
        try {
            save()
        } catch (e: DataIntegrityViolationException) {
            val conflict = generateSequence<Throwable>(e) { it.cause }.any { it.message?.contains(EXTERNAL_PORT_UNIQUE_INDEX) == true }
            throw if (conflict) BusinessException(ErrorCode.CONFLICT) else e
        }

    private companion object {
        /** 명세 503 `NO_FREE_PORT`: 100번 시도해도 빈 외부 포트를 못 찾았다 */
        const val MAX_PICK_ATTEMPTS = 100

        /** 5.9가 되살리는 기본 포트 3종. 이 순서로 만든다 */
        val DEFAULT_KINDS = listOf(PortForwardKind.SSH, PortForwardKind.HTTP, PortForwardKind.SVC)

        // V20261207141331__create_port_forwards.sql의 유니크 인덱스 이름
        const val EXTERNAL_PORT_UNIQUE_INDEX = "uq_port_forwards_external_port"
    }
}
