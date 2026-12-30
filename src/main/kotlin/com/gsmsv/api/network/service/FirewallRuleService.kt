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
import com.gsmsv.api.network.repository.FirewallSyncLock
import com.gsmsv.api.vm.domain.Vm
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service

private val log = KotlinLogging.logger {}

/**
 * VM 방화벽 규칙 목록·추가·삭제 (5.14~5.16). 로더가 돌려준 [Vm]과 [FirewallRule]을 받으므로 권한 판단은 끝난 상태다.
 *
 * 추가·삭제는 VM마다 차례 잠금([FirewallSyncLock]) 안에서 DB를 바꾸고 원하는 상태 전체를 Go에 보낸다 (내부 API 규약 4.1).
 * DB 트랜잭션 안에서 Go를 부르지 않는다(규약 7장·11장). 그래서 DB 작업은 [FirewallRuleStore]의 짧은 트랜잭션으로 끝내고,
 * Go 반영에 실패하면 DB를 바꾸기 전으로 직접 되돌리고, 그 상태를 Go에 한 번 더 보낸 뒤 처음 오류(503)를 돌려준다.
 */
@Service
class FirewallRuleService(
    private val store: FirewallRuleStore,
    private val syncLock: FirewallSyncLock,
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
        return syncLock.withLock(vm.id) {
            val added = store.add(vm.id, spec, PER_VM_LIMIT)
            sync(vm.id, added.state, revert = { store.revertAdd(added) })
            CreateFirewallRuleResponse(added.rule.id)
        }
    }

    /**
     * 지울 규칙을 뺀 상태를 Go에 먼저 반영하고 DB에서 지운다 (5.16). 반영에 실패하면 DB는 그대로고, 그 상태를 Go에 다시 보낸다.
     * 방화벽은 켠 채로 둔다.
     *
     * @throws com.gsmsv.api.global.exception.BusinessException 반영 실패는 503 `UPSTREAM_UNAVAILABLE`
     */
    fun delete(
        vm: Vm,
        rule: FirewallRule,
    ) {
        syncLock.withLock(vm.id) {
            sync(vm.id, store.state(vm.id, excludingRuleId = rule.id))
            store.delete(rule.id)
        }
    }

    /** 지워진 VM의 규칙 기록을 지운다. VM 방화벽은 가상화 서버에서 VM과 함께 사라진다 */
    fun removeAllOf(vm: Vm) {
        store.removeAll(vm.id)
    }

    /**
     * [state]를 Go에 반영한다. 실패하면 [revert]로 DB를 되돌리고 DB에 남은 상태를 한 번 더 보낸 뒤 처음 오류를 그대로 던진다.
     *
     * 가상화 서버는 규칙을 한 개씩 바꾸므로 실패해도 일부가 적용됐을 수 있다 (`syncVmFirewall`).
     * 다시 보내지 않으면 목록에 없는 규칙이 걸려 있거나 목록에 있는 규칙이 빠진 채로 남는다.
     */
    private fun sync(
        vmId: String,
        state: FirewallState,
        revert: () -> Unit = {},
    ) {
        try {
            send(vmId, state)
        } catch (e: Exception) {
            // BusinessException 외의 오류로 반영이 실패해도 DB를 되돌려야 한다
            restore(vmId, revert)
            throw e
        }
    }

    /** 여기서 난 오류는 사용자에게 줄 처음 오류를 가리지 않도록 로그로만 남긴다 */
    private fun restore(
        vmId: String,
        revert: () -> Unit,
    ) {
        try {
            revert()
        } catch (e: Exception) {
            log.error(e) { "반영에 실패한 방화벽 규칙을 DB에서 되돌리지 못했다: vmId=$vmId" }
        }
        // 되돌리지 못해 규칙이 DB에 남았어도 보낸다. DB에 있는 그대로 맞춰야 사용자가 목록에서 보고 지울 수 있다
        try {
            send(vmId, store.state(vmId))
        } catch (e: Exception) {
            log.warn(e) { "반영에 실패한 방화벽을 되돌린 상태로 다시 맞추지 못했다: vmId=$vmId" }
        }
    }

    private fun send(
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
