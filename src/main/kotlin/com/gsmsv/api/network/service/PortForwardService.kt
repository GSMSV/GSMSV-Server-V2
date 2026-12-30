package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.infra.network.PortProtocol
import com.gsmsv.api.infra.network.VmPortRule
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.domain.SyncStatus
import com.gsmsv.api.network.dto.CreatePortForwardResponse
import com.gsmsv.api.network.dto.PortForwardLimits
import com.gsmsv.api.network.dto.PortForwardListResponse
import com.gsmsv.api.network.dto.PortForwardResponse
import com.gsmsv.api.network.dto.RestoreDefaultsResponse
import com.gsmsv.api.network.dto.RestoredPortForward
import com.gsmsv.api.network.repository.NetworkSyncLock
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmStatus
import org.springframework.stereotype.Service

/**
 * 포트포워딩 목록·커스텀 추가·삭제·기본 포트 복원 (Network 5.6~5.9). 로더가 돌려준 [Vm]을 받으므로 권한 판단은 끝난 상태다.
 *
 * DB가 진실이다 (23번 9장). 바꿀 때마다 그 VM의 포트 차례([NetworkSyncLock]) 안에서 DB에 있는 포트 전체를 집합으로 만들어 Go에 통째로 보낸다.
 * DB 트랜잭션 안에서 Go를 부르지 않는다(규약 7장·11장). DB 작업은 [PortForwardStore]의 짧은 트랜잭션으로 끝내고,
 * 반영에 실패하면 DB를 바꾸기 전으로 직접 되돌린 뒤 그 오류를 돌려준다. 그래서 이 클래스의 바꾸는 메서드는 트랜잭션 안에서 부르지 않는다.
 */
@Service
class PortForwardService(
    private val store: PortForwardStore,
    private val syncLock: NetworkSyncLock,
    private val networkInfraClient: NetworkInfraClient,
    private val properties: PortForwardProperties,
) {
    fun list(vm: Vm): PortForwardListResponse =
        PortForwardListResponse(
            items = store.list(vm.id).map(::toResponse),
            publicHost = properties.publicHost,
            limits = PortForwardLimits(custom = properties.customLimit),
        )

    /**
     * 커스텀 범위에서 빈 외부 포트를 골라 레코드를 먼저 저장해 선점(유니크 제약)한 뒤 VM의 포트 집합 전체를 Go에 반영한다.
     *
     * 반영에 실패하면 저장한 레코드를 지운다 (명세 502 `GATEWAY_SYNC_FAILED`: 저장한 기록은 지운다).
     *
     * @throws BusinessException 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`, VM이 가동 중이 아니면 409 `CONFLICT`,
     *   커스텀 한도를 넘으면 422 `QUOTA_EXCEEDED`, 빈 외부 포트가 없으면 503 `NO_FREE_PORT`,
     *   다른 요청과 같은 외부 포트를 골랐으면 409 `CONFLICT`, 반영 실패는 502·503
     */
    fun create(
        vm: Vm,
        internalPort: Int,
        protocol: PortForwardProtocol,
        allowedSource: String?,
        description: String?,
    ): CreatePortForwardResponse {
        if (vm.internalIp == null) throw BusinessException(ErrorCode.VM_NO_INTERNAL_IP)
        // 삭제 중·정지된 VM의 IP는 회수될 수 있어, 그 앞으로 외부 포트를 열지 않는다
        if (vm.status != VmStatus.ACTIVE) throw BusinessException(ErrorCode.CONFLICT)

        return syncLock.withPorts(vm.id) {
            val added = store.addCustom(vm, internalPort, protocol, allowedSource, description)
            syncAdded(vm.id, added)
            val portForward = added.added.single()
            CreatePortForwardResponse(
                id = portForward.id,
                externalPort = portForward.externalPort,
                internalPort = portForward.internalPort,
                protocol = portForward.protocol.wire,
                syncStatus = SyncStatus.SYNCED.wire,
            )
        }
    }

    /**
     * 지울 포트를 뺀 집합 전체를 Go에 먼저 반영하고 DB에서 지운다 (5.8). 기본 포트도 지운다 (v1과 같다. 되돌리기는 5.9).
     *
     * [portForward]는 `SubResourceLoader`가 [vm] 아래에 있음을 확인한 자원이다.
     * 반영에 실패하면 DB는 그대로다 (502 `GATEWAY_SYNC_FAILED`). 보낼 룰이 없는 VM([PortState.internalIp])은 레코드만 지운다.
     */
    fun delete(
        vm: Vm,
        portForward: PortForward,
    ) {
        syncLock.withPorts(vm.id) {
            val remaining = store.state(vm.id, excludingId = portForward.id)
            val sent = send(vm.id, remaining)
            store.delete(portForward.id)
            if (sent) recordSynced(vm.id) { store.markSynced(vm.id, remaining) }
        }
    }

    /**
     * 기본 포트 3종 중 빠진 것만 다시 만들고 포트 집합 전체를 Go에 반영한다 (5.9). 빠진 게 없으면 0건으로 끝난다 (멱등).
     *
     * 반영에 실패하면 이번에 만든 레코드를 지운다 (502 `GATEWAY_SYNC_FAILED`).
     *
     * @throws BusinessException 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`, VM이 가동 중이 아니면 409 `CONFLICT`,
     *   계산한 외부 포트가 다른 포트와 겹치면 409 `CONFLICT`, 반영 실패는 502·503
     */
    fun restoreDefaults(vm: Vm): RestoreDefaultsResponse =
        syncLock.withPorts(vm.id) {
            val added = store.addMissingDefaults(vm)
            if (added.added.isNotEmpty()) syncAdded(vm.id, added)
            RestoreDefaultsResponse(
                restored = added.added.size,
                items = added.added.map { RestoredPortForward(id = it.id, kind = it.kind.wire, externalPort = it.externalPort) },
            )
        }

    /**
     * 삭제를 시작한 VM의 포트 규칙을 빈 집합으로 맞춰 모두 회수한다. 삭제 시작을 커밋한 뒤 부른다.
     * 그래야 차례를 기다리던 추가 요청이 삭제 중인 것을 보고 룰을 다시 열지 않는다.
     * 내부 IP가 없는 VM(만들기 실패 등)은 포트 규칙을 받은 적이 없다
     *
     * @throws BusinessException 반영 실패는 502·503
     */
    fun reclaimAllOf(vm: Vm) {
        val internalIp = vm.internalIp ?: return
        syncLock.withPorts(vm.id) { networkInfraClient.syncVmPorts(vm.id, internalIp, emptyList()) }
    }

    /**
     * DB에 있는 포트 전체로 집합을 다시 맞춘다 (내부 API 공통 규약 7장). 사용자 요청이 아니라 [NetworkResyncService]만 부른다.
     * 삭제 중이거나 내부 IP가 없는 VM은 보내지 않는다
     *
     * @throws BusinessException 반영 실패는 502·503
     */
    fun resync(vmId: String) {
        syncLock.withPorts(vmId) {
            val state = store.state(vmId)
            if (send(vmId, state)) recordSynced(vmId) { store.markSynced(vmId, state) }
        }
    }

    /** 지워진 VM의 포트 기록을 지워 외부 포트를 다시 쓸 수 있게 한다. 게이트웨이 룰은 VM 삭제가 먼저 회수한다 */
    fun removeAllOf(vm: Vm) {
        store.removeAll(vm.id)
    }

    private fun syncAdded(
        vmId: String,
        added: AddedPortForwards,
    ) {
        sendOrRevert(vmId, send = { send(vmId, added.state) }, revert = { store.revertAdd(added) })
        recordSynced(vmId) { store.markSynced(vmId, added.state) }
    }

    /** 포트 집합을 [state]로 교체한다. 보내지 않는 VM이면 false */
    private fun send(
        vmId: String,
        state: PortState,
    ): Boolean {
        val internalIp = state.internalIp ?: return false
        networkInfraClient.syncVmPorts(vmId, internalIp, state.portForwards.map(::toRule))
        return true
    }

    private fun toRule(portForward: PortForward) =
        VmPortRule(
            id = portForward.id,
            external = portForward.externalPort,
            internal = portForward.internalPort,
            protocol =
                when (portForward.protocol) {
                    PortForwardProtocol.TCP -> PortProtocol.TCP
                    PortForwardProtocol.UDP -> PortProtocol.UDP
                },
            allowedSource = portForward.allowedSource,
        )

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
}

/** 정책([DefaultPortPolicy])이 정한 기본 포트 하나 */
data class DefaultPortForward(
    val kind: PortForwardKind,
    val externalPort: Int,
    val internalPort: Int,
)
