package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.infra.network.PortProtocol
import com.gsmsv.api.infra.network.VmPortRule
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.dto.CreatePortForwardResponse
import com.gsmsv.api.network.dto.PortForwardLimits
import com.gsmsv.api.network.dto.PortForwardListResponse
import com.gsmsv.api.network.dto.PortForwardResponse
import com.gsmsv.api.network.dto.RestoreDefaultsResponse
import com.gsmsv.api.network.dto.RestoredPortForward
import com.gsmsv.api.network.repository.PortForwardLock
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import kotlin.random.Random

/**
 * 포트포워딩 목록·커스텀 추가·삭제·기본 포트 복원 (Network 5.6~5.9). 로더가 돌려준 [Vm]을 받으므로 권한 판단은 끝난 상태다.
 *
 * DB가 진실이다 (23번 9장). 바꿀 때마다 DB에 있는 그 VM의 포트 전체를 집합으로 만들어 Go에 통째로 보낸다.
 */
@Service
class PortForwardService(
    private val repository: PortForwardRepository,
    private val lock: PortForwardLock,
    private val networkInfraClient: NetworkInfraClient,
    private val properties: PortForwardProperties,
    private val defaultPortPolicy: DefaultPortPolicy,
) {
    @Transactional(readOnly = true)
    fun list(vm: Vm): PortForwardListResponse =
        PortForwardListResponse(
            items = repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).map(::toResponse),
            publicHost = properties.publicHost,
            limits = PortForwardLimits(custom = properties.customLimit),
        )

    /**
     * 커스텀 범위에서 빈 외부 포트를 골라 레코드를 먼저 저장해 선점(유니크 제약)한 뒤 VM의 포트 집합 전체를 Go에 반영한다.
     *
     * 반영에 실패하면 예외가 트랜잭션을 되돌려 저장한 레코드도 사라진다 (명세 502 `GATEWAY_SYNC_FAILED`: 저장한 기록은 지운다).
     *
     * @throws BusinessException 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`, VM이 가동 중이 아니면 409 `CONFLICT`,
     *   커스텀 한도를 넘으면 422 `QUOTA_EXCEEDED`, 빈 외부 포트가 없으면 503 `NO_FREE_PORT`,
     *   다른 요청과 같은 외부 포트를 골랐으면 409 `CONFLICT`, 반영 실패는 502·503
     */
    @Transactional
    fun create(
        vm: Vm,
        internalPort: Int,
        protocol: PortForwardProtocol,
        allowedSource: String?,
        description: String?,
    ): CreatePortForwardResponse {
        val internalIp = vm.internalIp ?: throw BusinessException(ErrorCode.VM_NO_INTERNAL_IP)
        // 삭제 중·정지된 VM의 IP는 회수될 수 있어, 그 앞으로 외부 포트를 열지 않는다
        if (vm.status != VmStatus.ACTIVE) throw BusinessException(ErrorCode.CONFLICT)

        lock.lock(vm.id)
        val used = repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM)
        if (used >= properties.customLimit) {
            throw BusinessException(
                ErrorCode.QUOTA_EXCEEDED,
                details = mapOf("limit" to properties.customLimit, "used" to used.toInt()),
            )
        }

        val portForward =
            try {
                repository.saveAndFlush(
                    PortForward.createCustom(
                        id = IdGenerator.subResourceId(SubResourceType.PORT_FORWARD),
                        vmId = vm.id,
                        externalPort = pickFreeExternalPort(),
                        internalPort = internalPort,
                        protocol = protocol,
                        allowedSource = allowedSource,
                        description = description,
                    ),
                )
            } catch (e: DataIntegrityViolationException) {
                // 다른 VM의 요청이 같은 번호를 먼저 잡았다. 명세대로 409로 알려 다시 시도하게 한다
                if (e.isExternalPortConflict()) throw BusinessException(ErrorCode.CONFLICT)
                throw e
            }

        syncPorts(vm.id, internalIp)
        return CreatePortForwardResponse(
            id = portForward.id,
            externalPort = portForward.externalPort,
            internalPort = portForward.internalPort,
            protocol = portForward.protocol.wire,
            syncStatus = portForward.syncStatus.wire,
        )
    }

    /**
     * 포트포워딩 하나를 지우고 남은 포트 집합 전체를 Go에 반영한다 (5.8). 기본 포트도 지운다 (v1과 같다. 되돌리기는 5.9).
     *
     * [portForward]는 `SubResourceLoader`가 [vm] 아래에 있음을 확인한 자원이다.
     * 반영에 실패하면 예외가 트랜잭션을 되돌려 지운 레코드도 돌아온다 (502 `GATEWAY_SYNC_FAILED`).
     */
    @Transactional
    fun delete(
        vm: Vm,
        portForward: PortForward,
    ) {
        lock.lock(vm.id)
        repository.delete(portForward)
        repository.flush()

        // 내부 IP가 없으면 게이트웨이에 올라간 룰도 없다. 삭제 중인 VM은 룰을 이미 회수해서, 남은 집합을 보내면 룰이 되살아난다
        val internalIp = vm.internalIp ?: return
        if (vm.status == VmStatus.DELETING || vm.status == VmStatus.DELETED) return
        syncPorts(vm.id, internalIp)
    }

    /**
     * 기본 포트 3종 중 빠진 것만 다시 만들고 포트 집합 전체를 Go에 반영한다 (5.9). 빠진 게 없으면 0건으로 끝난다 (멱등).
     *
     * 반영에 실패하면 예외가 트랜잭션을 되돌려 만든 레코드도 사라진다 (502 `GATEWAY_SYNC_FAILED`).
     *
     * @throws BusinessException 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`, VM이 가동 중이 아니면 409 `CONFLICT`,
     *   계산한 외부 포트가 다른 포트와 겹치면 409 `CONFLICT`, 반영 실패는 502·503
     */
    @Transactional
    fun restoreDefaults(vm: Vm): RestoreDefaultsResponse {
        lock.lock(vm.id)
        val present = repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).map { it.kind }.toSet()
        val missing = DEFAULT_KINDS.filterNot { it in present }
        if (missing.isEmpty()) return RestoreDefaultsResponse(restored = 0, items = emptyList())

        val internalIp = vm.internalIp ?: throw BusinessException(ErrorCode.VM_NO_INTERNAL_IP)
        // 추가(5.7)와 같은 이유로 가동 중이 아닌 VM 앞으로는 외부 포트를 열지 않는다
        if (vm.status != VmStatus.ACTIVE) throw BusinessException(ErrorCode.CONFLICT)

        val restored =
            try {
                saveDefaults(vm, defaultPortPolicy.allocate(vm, missing))
            } catch (e: DataIntegrityViolationException) {
                // 계산한 외부 포트를 다른 VM이 먼저 잡았다
                if (e.isExternalPortConflict()) throw BusinessException(ErrorCode.CONFLICT)
                throw e
            }

        syncPorts(vm.id, internalIp)
        return RestoreDefaultsResponse(
            restored = restored.size,
            items = restored.map { RestoredPortForward(id = it.id, kind = it.kind.wire, externalPort = it.externalPort) },
        )
    }

    /**
     * VM의 기본 포트(SSH·HTTP·SVC)를 저장한다. 레코드는 `pending`으로 남고, Go 반영은 부르는 쪽이 VM 생성 흐름에서 맡는다.
     *
     * **(미정)** 기본 포트의 외부 포트 규칙(23번 4.12)이 정해지지 않아 외부 포트는 부르는 쪽이 넘긴다. 아직 부르는 곳은 없다.
     */
    @Transactional
    fun saveDefaults(
        vm: Vm,
        defaults: List<DefaultPortForward>,
    ): List<PortForward> {
        require(defaults.map { it.kind }.toSet().size == defaults.size) { "같은 종류의 기본 포트가 겹칩니다." }
        lock.lock(vm.id)
        return repository.saveAllAndFlush(
            defaults.map {
                PortForward.createDefault(
                    id = IdGenerator.subResourceId(SubResourceType.PORT_FORWARD),
                    vmId = vm.id,
                    kind = it.kind,
                    externalPort = it.externalPort,
                    internalPort = it.internalPort,
                )
            },
        )
    }

    /** 지워진 VM의 포트 기록을 지워 외부 포트를 다시 쓸 수 있게 한다. 게이트웨이 룰은 VM 삭제가 먼저 회수한다 */
    @Transactional
    fun removeAllOf(vm: Vm) {
        repository.deleteAllByVmId(vm.id)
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

    /** DB에 있는 VM의 포트 전체로 집합을 교체하고, 반영된 포트를 `synced`로 바꾼다 */
    private fun syncPorts(
        vmId: String,
        internalIp: String,
    ) {
        val portForwards = repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vmId)
        val rules =
            portForwards.map {
                VmPortRule(
                    id = it.id,
                    external = it.externalPort,
                    internal = it.internalPort,
                    protocol =
                        when (it.protocol) {
                            PortForwardProtocol.TCP -> PortProtocol.TCP
                            PortForwardProtocol.UDP -> PortProtocol.UDP
                        },
                    allowedSource = it.allowedSource,
                )
            }
        networkInfraClient.syncVmPorts(vmId, internalIp, rules)
        portForwards.forEach { it.markSynced() }
    }

    private fun DataIntegrityViolationException.isExternalPortConflict(): Boolean =
        generateSequence<Throwable>(this) { it.cause }.any { it.message?.contains(EXTERNAL_PORT_UNIQUE_INDEX) == true }

    private fun toResponse(portForward: PortForward) =
        PortForwardResponse(
            id = portForward.id,
            kind = portForward.kind.wire,
            externalPort = portForward.externalPort,
            internalPort = portForward.internalPort,
            protocol = portForward.protocol.wire,
            allowedSource = portForward.allowedSource,
            description = portForward.description,
        )

    private companion object {
        /** 명세 503 `NO_FREE_PORT`: 100번 시도해도 빈 외부 포트를 못 찾았다 */
        const val MAX_PICK_ATTEMPTS = 100

        /** 5.9가 되살리는 기본 포트 3종. 이 순서로 만든다 */
        val DEFAULT_KINDS = listOf(PortForwardKind.SSH, PortForwardKind.HTTP, PortForwardKind.SVC)

        // V20261207141331__create_port_forwards.sql의 유니크 인덱스 이름
        const val EXTERNAL_PORT_UNIQUE_INDEX = "uq_port_forwards_external_port"
    }
}

/** VM 생성 흐름이 넘기는 기본 포트 하나 */
data class DefaultPortForward(
    val kind: PortForwardKind,
    val externalPort: Int,
    val internalPort: Int,
)
