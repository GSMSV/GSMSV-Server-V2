package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.infra.network.HttpsRoute
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.network.config.HttpsDomainProperties
import com.gsmsv.api.network.domain.HttpsDomain
import com.gsmsv.api.network.domain.SyncStatus
import com.gsmsv.api.network.dto.CreateDomainResponse
import com.gsmsv.api.network.dto.DomainLimits
import com.gsmsv.api.network.dto.DomainListResponse
import com.gsmsv.api.network.dto.DomainResponse
import com.gsmsv.api.network.dto.UpdateDomainResponse
import com.gsmsv.api.network.repository.NetworkSyncLock
import com.gsmsv.api.vm.domain.Vm
import org.springframework.stereotype.Service

/**
 * HTTPS 도메인 목록·연결·수정·삭제 (Network 5.10~5.13). 로더가 돌려준 [Vm]·[HttpsDomain]을 받으므로 권한 판단은 끝난 상태다.
 *
 * DB가 진실이다 (23번 9장). 바꿀 때마다 라우트 차례([NetworkSyncLock]) 안에서 DB의 활성 도메인 전체로 라우트 목록을 만들어 Go에 통째로 보낸다.
 * DB 트랜잭션 안에서 Go를 부르지 않는다(규약 7장·11장). DB 작업은 [DomainStore]의 짧은 트랜잭션으로 끝내고,
 * 반영에 실패하면 DB를 바꾸기 전으로 직접 되돌린 뒤 그 오류를 돌려준다. 그래서 이 클래스의 바꾸는 메서드는 트랜잭션 안에서 부르지 않는다.
 */
@Service
class DomainService(
    private val store: DomainStore,
    private val syncLock: NetworkSyncLock,
    private val networkInfraClient: NetworkInfraClient,
    private val properties: HttpsDomainProperties,
) {
    fun list(vm: Vm): DomainListResponse =
        DomainListResponse(
            items = store.list(vm.id).map(::toResponse),
            limits = DomainLimits(perVm = properties.perVmLimit),
        )

    /**
     * 레코드를 먼저 저장해 서브도메인을 선점(유니크 제약)한 뒤 라우트 전체를 Go에 반영한다.
     *
     * 반영에 실패하면 저장한 레코드를 지운다 (명세 502 `GATEWAY_SYNC_FAILED`: 저장한 기록은 지운다).
     *
     * @throws BusinessException 예약어는 400 `VALIDATION_FAILED`, 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`, 삭제 중인 VM이면 409 `CONFLICT`,
     *   VM당 한도를 넘으면 422 `QUOTA_EXCEEDED`, 이미 쓰는 서브도메인이면 409 `ALREADY_EXISTS`, 반영 실패는 502·503
     */
    fun create(
        vm: Vm,
        subdomain: String,
        internalPort: Int,
    ): CreateDomainResponse {
        requireNotReserved(subdomain)
        if (vm.internalIp == null) throw BusinessException(ErrorCode.VM_NO_INTERNAL_IP)

        return syncLock.withRoutes {
            val added = store.add(vm.id, subdomain, internalPort)
            sendOrRevert(ROUTES, send = { send(added.state) }, revert = { store.revertAdd(added) })
            recordSynced(ROUTES) { store.recordSync(added.state) }
            CreateDomainResponse(
                id = added.domain.id,
                url = urlOf(added.domain.subdomain),
                syncStatus = syncStatusOf(added.domain, added.state).wire,
            )
        }
    }

    /**
     * 서브도메인이나 내부 포트를 바꾸고 라우트 전체를 Go에 다시 반영한다 (5.12). 보내지 않은 칸은 그대로 둔다.
     * [domain]은 하위 자원 로더(부모 VM GRN + 도메인 id)를 통과한 값이다. 서브도메인을 바꿔도 id는 그대로다.
     *
     * 바뀐 게 없으면 반영하지 않고 지금 값을 돌려준다. 반영에 실패하면 수정 전 값으로 되돌린다.
     *
     * @throws BusinessException 바꿀 칸이 하나도 없거나 예약어면 400 `VALIDATION_FAILED`, 그사이 지워졌으면 404 `RESOURCE_NOT_FOUND`,
     *   다른 도메인이 쓰는 서브도메인이면 409 `ALREADY_EXISTS`, 반영 실패는 502·503
     */
    fun update(
        domain: HttpsDomain,
        subdomain: String?,
        internalPort: Int?,
    ): UpdateDomainResponse {
        if (subdomain == null && internalPort == null) throw invalidField(null, "적어도 한 칸은 보내야 합니다.")
        // 쓰던 이름은 나중에 예약어가 돼도 유지하므로 바꿀 때만 검사한다
        subdomain?.takeIf { it != domain.subdomain }?.let(::requireNotReserved)
        return syncLock.withRoutes {
            val changed = store.change(domain, subdomain, internalPort)
            val state = changed.state
            if (state != null) {
                sendOrRevert(ROUTES, send = { send(state) }, revert = { store.revertChange(changed) })
                recordSynced(ROUTES) { store.recordSync(state) }
            }
            UpdateDomainResponse(
                id = changed.domain.id,
                url = urlOf(changed.domain.subdomain),
                internalPort = changed.domain.internalPort,
                syncStatus = (state?.let { syncStatusOf(changed.domain, it) } ?: changed.domain.syncStatus).wire,
            )
        }
    }

    /**
     * 지울 도메인을 뺀 활성 도메인 전체로 라우트를 먼저 교체하고 DB에서 지운다 (5.13). [domain]은 하위 자원 로더를 통과한 값이다.
     *
     * 지운 라우트만 빼 달라고 하지 않고 전체를 다시 보내므로, 게이트웨이에 지운 라우트가 남지 않는다.
     * 반영에 실패하면 기록은 그대로다 (502 `GATEWAY_SYNC_FAILED`).
     *
     * @throws BusinessException 반영 실패는 502·503
     */
    fun delete(domain: HttpsDomain) {
        syncLock.withRoutes {
            val remaining = store.state(excludingId = domain.id)
            send(remaining)
            store.delete(domain.id)
            recordSynced(ROUTES) { store.recordSync(remaining) }
        }
    }

    /**
     * DB의 활성 도메인 전체로 라우트를 다시 보낸다. VM 삭제가 삭제 시작을 커밋한 뒤 그 VM의 라우트를 회수할 때와 [NetworkResyncService]가 부른다.
     * 삭제 중인 VM은 활성 목록에서 빠지므로([com.gsmsv.api.vm.service.VmService.internalIpsOf]) 그 VM의 라우트가 사라진다.
     *
     * @throws BusinessException 반영 실패는 502 `GATEWAY_SYNC_FAILED`, 503 `UPSTREAM_UNAVAILABLE`
     */
    fun resyncRoutes() {
        syncLock.withRoutes {
            val state = store.state()
            send(state)
            recordSynced(ROUTES) { store.recordSync(state) }
        }
    }

    /** 지워진 VM의 도메인 기록을 지워 서브도메인을 다시 쓸 수 있게 한다. 라우트는 VM 삭제가 먼저 회수한다 */
    fun removeAllOf(vm: Vm) {
        store.removeAll(vm.id)
    }

    private fun send(state: RouteState) {
        networkInfraClient.syncHttpsRoutes(
            state.routed.map { (domain, internalIp) ->
                HttpsRoute.toVm(id = domain.id, host = hostOf(domain.subdomain), upstream = "$internalIp:${domain.internalPort}")
            },
        )
    }

    private fun syncStatusOf(
        domain: HttpsDomain,
        state: RouteState,
    ): SyncStatus = if (domain.id in state.routedIds) SyncStatus.SYNCED else SyncStatus.PENDING

    private fun requireNotReserved(subdomain: String) {
        if (subdomain in properties.reservedSubdomains) {
            throw invalidField("subdomain", "예약어는 서브도메인으로 쓸 수 없습니다.")
        }
    }

    private fun invalidField(
        field: String?,
        reason: String,
    ): BusinessException =
        BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail(field, reason))))

    private fun toResponse(domain: HttpsDomain) =
        DomainResponse(
            id = domain.id,
            subdomain = domain.subdomain,
            url = urlOf(domain.subdomain),
            internalPort = domain.internalPort,
            syncStatus = domain.syncStatus.wire,
        )

    private fun hostOf(subdomain: String) = "$subdomain.${properties.baseDomain}"

    private fun urlOf(subdomain: String) = "https://${hostOf(subdomain)}"

    private companion object {
        /** 로그에 남기는 대상 이름. 라우트는 VM별이 아니라 목록 전체가 한 대상이다 */
        const val ROUTES = "https-routes"
    }
}
