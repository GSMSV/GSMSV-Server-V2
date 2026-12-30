package com.gsmsv.api.network.service

import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPage
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.infra.network.VmFirewallRule
import com.gsmsv.api.network.domain.FirewallRule
import com.gsmsv.api.network.domain.FirewallRuleSpec
import com.gsmsv.api.network.dto.CreateFirewallRuleRequest
import com.gsmsv.api.network.dto.CreateFirewallRuleResponse
import com.gsmsv.api.network.dto.FirewallRuleLimits
import com.gsmsv.api.network.dto.FirewallRulePageResponse
import com.gsmsv.api.network.dto.FirewallRuleResponse
import com.gsmsv.api.network.repository.NetworkSyncLock
import com.gsmsv.api.vm.domain.Vm
import org.springframework.stereotype.Service

/**
 * VM 방화벽 규칙 목록·추가·삭제 (5.14~5.16). 로더가 돌려준 [Vm]과 [FirewallRule]을 받으므로 권한 판단은 끝난 상태다.
 *
 * 추가·삭제는 VM마다 차례 잠금([NetworkSyncLock]) 안에서 DB를 바꾸고 원하는 상태 전체를 Go에 보낸다 (내부 API 규약 4.1).
 * DB 트랜잭션 안에서 Go를 부르지 않는다(규약 7장·11장). 그래서 DB 작업은 [FirewallRuleStore]의 짧은 트랜잭션으로 끝내고,
 * Go 반영에 실패하면 DB를 바꾸기 전으로 직접 되돌린 뒤 그 오류(503)를 돌려준다.
 */
@Service
class FirewallRuleService(
    private val store: FirewallRuleStore,
    private val syncLock: NetworkSyncLock,
    private val networkInfraClient: NetworkInfraClient,
) {
    /** 목록은 Go에 묻지 않고 DB 값만 읽는다 (원천은 DB다). 정렬은 Go에 보내는 순서와 같은 만든 순서다 */
    fun list(
        vm: Vm,
        page: CursorPageRequest,
    ): FirewallRulePageResponse {
        val cursor = page.decodedCursor()
        val state = store.state(vm.id)
        val rows =
            state.rules
                .filter { cursor == null || isAfter(it, cursor) }
                .take(page.limit + 1)
        val result = CursorPage.of(rows, page.limit, { Cursor(it.createdAt, it.id) }, FirewallRuleResponse::from)
        return FirewallRulePageResponse(
            enabled = state.enabled,
            items = result.items,
            limits = FirewallRuleLimits(PER_VM_LIMIT),
            nextCursor = result.nextCursor,
        )
    }

    /**
     * 규칙을 저장하고 방화벽을 켠 뒤 원하는 상태 전체를 Go에 보낸다 (5.15).
     *
     * @throws com.gsmsv.api.global.exception.BusinessException 형식 오류는 400 `VALIDATION_FAILED`,
     *   VM당 한도를 넘으면 422 `QUOTA_EXCEEDED`, 반영 실패는 503 `UPSTREAM_UNAVAILABLE`
     */
    fun create(
        vm: Vm,
        request: CreateFirewallRuleRequest,
    ): CreateFirewallRuleResponse {
        val spec = FirewallRuleSpec.of(request.action, request.direction, request.protocol, request.dport, request.source)
        return syncLock.withFirewall(vm.id) {
            val added = store.add(vm.id, spec, PER_VM_LIMIT)
            try {
                sync(vm.id, added.state)
            } catch (e: Exception) {
                // BusinessException 외의 오류로 반영이 실패해도 DB를 되돌려야 한다
                store.revertAdd(added)
                throw e
            }
            CreateFirewallRuleResponse(added.rule.id)
        }
    }

    /**
     * 지울 규칙을 뺀 상태를 Go에 먼저 반영하고 DB에서 지운다 (5.16). 반영에 실패하면 DB는 그대로다. 방화벽은 켠 채로 둔다.
     *
     * @throws com.gsmsv.api.global.exception.BusinessException 반영 실패는 503 `UPSTREAM_UNAVAILABLE`
     */
    fun delete(
        vm: Vm,
        rule: FirewallRule,
    ) {
        syncLock.withFirewall(vm.id) {
            sync(vm.id, store.state(vm.id, excludingRuleId = rule.id))
            store.delete(rule.id)
        }
    }

    /**
     * DB에 있는 원하는 상태 전체를 다시 보낸다 (내부 API 공통 규약 7장). 사용자 요청이 아니라 [NetworkResyncService]만 부른다.
     * 규칙을 만든 적이 없는 VM도 꺼짐·빈 목록으로 보낸다. 그래야 시스템 규칙이 없는 이미 있는 VM에 기본 차단이 걸린다.
     *
     * 실패해도 여기서 다시 보내지 않는다. 되돌릴 DB 변경이 없고, 못 보낸 대상은 [NetworkResyncPoller]가 다음 확인 때 다시 보낸다.
     *
     * @throws com.gsmsv.api.global.exception.BusinessException 반영 실패는 503 `UPSTREAM_UNAVAILABLE`
     */
    fun resync(vmId: String) {
        syncLock.withFirewall(vmId) {
            val state = store.resyncState(vmId) ?: return@withFirewall
            networkInfraClient.syncVmFirewall(vmId, state.enabled, state.rules.map(::toInfraRule))
        }
    }

    /** 지워진 VM의 규칙 기록을 지운다. VM 방화벽은 가상화 서버에서 VM과 함께 사라진다 */
    fun removeAllOf(vm: Vm) {
        store.removeAll(vm.id)
    }

    private fun sync(
        vmId: String,
        state: FirewallState,
    ) {
        networkInfraClient.syncVmFirewall(vmId, state.enabled, state.rules.map(::toInfraRule))
    }

    private fun toInfraRule(rule: FirewallRule) =
        VmFirewallRule(
            id = rule.id,
            action = rule.action.wire,
            direction = rule.direction.wire,
            protocol = rule.protocol.wire,
            dport = rule.dport,
            source = rule.source,
        )

    private fun isAfter(
        rule: FirewallRule,
        cursor: Cursor,
    ): Boolean = rule.createdAt > cursor.createdAt || (rule.createdAt == cursor.createdAt && rule.id > cursor.id)

    companion object {
        /** VM당 규칙 수 상한 (Network 5.15) */
        const val PER_VM_LIMIT = 20
    }
}
