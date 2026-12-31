package com.gsmsv.api.infra.network

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.infra.config.InfraProfiles
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Go 연동 전까지 쓰는 모의 구현 (`dev`·`local`). 받은 요청을 기억해 테스트에서 검사할 수 있다.
 * [failWith]를 지정하면 다음 호출부터 그 오류로 실패한다.
 */
@Component
@Profile(InfraProfiles.MOCK)
class FakeNetworkInfraClient : NetworkInfraClient {
    data class PortSyncCall(
        val vmId: String,
        val internalIp: String,
        val ports: List<VmPortRule>,
    )

    val portSyncCalls: MutableList<PortSyncCall> = CopyOnWriteArrayList()
    val routeSyncCalls: MutableList<List<HttpsRoute>> = CopyOnWriteArrayList()

    data class FirewallSyncCall(
        val vmId: String,
        val enabled: Boolean,
        val rules: List<VmFirewallRule>,
    )

    val firewallSyncCalls: MutableList<FirewallSyncCall> = CopyOnWriteArrayList()

    private val firewallByVm = ConcurrentHashMap<String, FirewallSyncCall>()
    private val portsByVm = ConcurrentHashMap<String, List<VmPortRule>>()
    private val failure = AtomicReference<BusinessException?>(null)

    /** VM별로 마지막에 받은 포트 집합 */
    fun currentPorts(vmId: String): List<VmPortRule> = portsByVm[vmId].orEmpty()

    /** 마지막에 받은 HTTPS 라우트 전체 목록 */
    fun currentRoutes(): List<HttpsRoute> = routeSyncCalls.lastOrNull().orEmpty()

    /** VM별로 마지막에 받은 방화벽 상태. 받은 적이 없으면 null */
    fun currentFirewall(vmId: String): FirewallSyncCall? = firewallByVm[vmId]

    fun failWith(exception: BusinessException?) = failure.set(exception)

    fun reset() {
        portSyncCalls.clear()
        routeSyncCalls.clear()
        firewallSyncCalls.clear()
        portsByVm.clear()
        firewallByVm.clear()
        failure.set(null)
    }

    override fun syncVmPorts(
        vmId: String,
        internalIp: String,
        ports: List<VmPortRule>,
    ): PortSyncResult {
        failure.get()?.let { throw it }
        portSyncCalls.record(PortSyncCall(vmId, internalIp, ports))
        val before =
            portsByVm
                .put(vmId, ports)
                .orEmpty()
                .map { it.id }
                .toSet()
        val after = ports.map { it.id }.toSet()
        if (ports.isEmpty()) portsByVm.remove(vmId)
        return PortSyncResult(applied = true, added = (after - before).size, removed = (before - after).size)
    }

    override fun syncVmFirewall(
        vmId: String,
        enabled: Boolean,
        rules: List<VmFirewallRule>,
    ): FirewallSyncResult {
        failure.get()?.let { throw it }
        val before =
            currentFirewall(vmId)
                ?.rules
                .orEmpty()
                .map { it.id }
                .toSet()
        val call = FirewallSyncCall(vmId, enabled, rules)
        firewallSyncCalls.record(call)
        firewallByVm[vmId] = call
        val after = rules.map { it.id }.toSet()
        return FirewallSyncResult(applied = true, added = (after - before).size, removed = (before - after).size)
    }

    override fun syncHttpsRoutes(routes: List<HttpsRoute>): RouteSyncResult {
        failure.get()?.let { throw it }
        routeSyncCalls.record(routes)
        return RouteSyncResult(applied = true)
    }

    // 주기 재전송이 계속 부르므로, 오래 켜 둔 개발 서버에서 기록이 끝없이 쌓이지 않게 오래된 것부터 버린다
    private fun <T> MutableList<T>.record(call: T) {
        add(call)
        if (size > MAX_RECORDED_CALLS) removeAt(0)
    }

    private companion object {
        const val MAX_RECORDED_CALLS = 1_000
    }
}
