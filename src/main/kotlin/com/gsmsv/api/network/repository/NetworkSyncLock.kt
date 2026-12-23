package com.gsmsv.api.network.repository

import com.gsmsv.api.global.lock.SessionAdvisoryLock
import org.springframework.stereotype.Component

/**
 * 같은 대상의 맞추기 요청을 한 번에 하나씩 보내게 하는 차례 잠금 (내부 API 공통 규약 4.1).
 *
 * 대상 전체를 통째로 교체하므로, 두 요청이 거꾸로 도착하거나 서로의 새 행을 못 본 채 보내면 나중 요청이 앞 요청의 규칙을 지운다.
 * 그래서 보낼 상태는 차례를 잡은 뒤 DB에서 읽는다. 개수 검사와 추가도 이 차례 안에서 하므로 한도를 넘겨 저장되지 않는다.
 *
 * `@Repository`로 두면 [withPorts] 등에 넘긴 작업의 예외가 JPA 예외로 바뀌므로 `@Component`로 둔다.
 *
 * 같은 VM이라도 포트와 방화벽은 다른 대상이라 키 접두사로 나눈다. 차례 하나를 쥔 채 다른 차례를 잡지 않는다 ([SessionAdvisoryLock]).
 */
@Component
class NetworkSyncLock(
    private val sessionLock: SessionAdvisoryLock,
) {
    /** VM 하나의 포트 집합 (13.6). 다른 VM과의 외부 포트 충돌은 유니크 제약이 막는다 */
    fun <T> withPorts(
        vmId: String,
        block: () -> T,
    ): T = sessionLock.withLock("network:port-forwards:$vmId", block)

    /** VM 하나의 방화벽 */
    fun <T> withFirewall(
        vmId: String,
        block: () -> T,
    ): T = sessionLock.withLock("network:firewall:$vmId", block)

    /** HTTPS 라우트 목록 전체 (13.7) */
    fun <T> withRoutes(block: () -> T): T = sessionLock.withLock("network:https-routes", block)
}
