package com.gsmsv.api.network.service

import com.gsmsv.api.vm.service.VmService
import org.springframework.stereotype.Service

/** 원하는 상태를 다시 보낼 대상 하나. 차례 잠금의 단위와 같다 (내부 API 공통 규약 4.1) */
sealed interface NetworkTarget {
    data object HttpsRoutes : NetworkTarget

    data class Ports(
        val vmId: String,
    ) : NetworkTarget

    data class Firewall(
        val vmId: String,
    ) : NetworkTarget
}

/**
 * 네트워크 원하는 상태를 다시 보낸다 (내부 API 공통 규약 7장).
 *
 * `sync_status`와 관계없이 DB 값 전체를 보낸다. Infra 반영은 성공했는데 DB 기록이 실패한 어긋남은 상태 칸에 드러나지 않기 때문이다 (#259).
 * 원터치 배포의 라우트와 Kubernetes 테넌트처럼 서버에 아직 없는 대상은 만들 때 더한다.
 */
@Service
class NetworkResyncService(
    private val vmService: VmService,
    private val domainService: DomainService,
    private val portForwardService: PortForwardService,
    private val firewallRuleService: FirewallRuleService,
) {
    /**
     * 다시 보낼 대상 전체. 순서는 HTTPS 라우트 목록 → VM마다 포트 → VM 방화벽이다.
     * VM의 포트나 방화벽을 처음 받으면 기본 차단이 걸리므로, 라우트를 먼저 보내야 HTTPS로 오는 새 연결이 막히지 않는다
     */
    fun targets(): List<NetworkTarget> =
        listOf(NetworkTarget.HttpsRoutes) +
            vmService.networkVmIds().flatMap { listOf(NetworkTarget.Ports(it), NetworkTarget.Firewall(it)) }

    /**
     * 대상의 차례를 잡은 뒤 DB에서 읽어 트랜잭션 밖에서 보낸다. [targets]를 고른 뒤 삭제가 시작된 VM은 보내지 않고 넘어간다.
     *
     * @throws com.gsmsv.api.global.exception.BusinessException 반영 실패는 502·503
     */
    fun send(target: NetworkTarget) =
        when (target) {
            NetworkTarget.HttpsRoutes -> domainService.resyncRoutes()
            is NetworkTarget.Ports -> portForwardService.resync(target.vmId)
            is NetworkTarget.Firewall -> firewallRuleService.resync(target.vmId)
        }
}
