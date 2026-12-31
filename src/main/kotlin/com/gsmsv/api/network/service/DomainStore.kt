package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.network.config.HttpsDomainProperties
import com.gsmsv.api.network.domain.HttpsDomain
import com.gsmsv.api.network.domain.SyncStatus
import com.gsmsv.api.network.repository.HttpsDomainRepository
import com.gsmsv.api.vm.service.VmService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val log = KotlinLogging.logger {}

/** 라우트로 보낼 도메인과 그 VM의 내부 IP */
data class RoutedDomain(
    val domain: HttpsDomain,
    val internalIp: String,
)

/** HTTPS 라우트 목록 전체의 원하는 상태. [unroutedIds]는 지워졌거나 삭제 중이거나 내부 IP가 없는 VM의 도메인이라 라우트에서 뺀다 */
data class RouteState(
    val routed: List<RoutedDomain>,
    val unroutedIds: Set<String>,
) {
    val routedIds: Set<String>
        get() = routed.map { it.domain.id }.toSet()
}

data class AddedDomain(
    val domain: HttpsDomain,
    val state: RouteState,
)

/** 도메인의 바꿀 수 있는 값. 반영에 실패했을 때 되돌리려고 수정 전 값을 담아 둔다 */
data class DomainValues(
    val subdomain: String,
    val internalPort: Int,
    val syncStatus: SyncStatus,
)

/** 수정한 결과. 바뀐 게 없으면 [previous]와 [state]가 null이다 */
data class ChangedDomain(
    val domain: HttpsDomain,
    val previous: DomainValues?,
    val state: RouteState?,
)

/**
 * HTTPS 도메인의 DB 쪽 작업. 트랜잭션마다 짧게 끝내고, Infra 호출은 [DomainService]가 트랜잭션 밖에서 한다
 * (내부 API 공통 규약 7장: DB 트랜잭션 안에서 Infra를 부르지 않는다).
 *
 * 도메인을 바꾸거나 보낼 상태를 읽는 메서드는 라우트 차례를 쥔 채 부른다
 */
@Service
class DomainStore(
    private val domainRepository: HttpsDomainRepository,
    private val vmService: VmService,
    private val properties: HttpsDomainProperties,
) {
    @Transactional(readOnly = true)
    fun list(vmId: String): List<HttpsDomain> = domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vmId)

    /**
     * @throws BusinessException VM당 한도를 넘으면 422 `QUOTA_EXCEEDED`, 이미 쓰는 서브도메인이면 409 `ALREADY_EXISTS`,
     *   삭제 중이거나 지워진 VM이면 409 `CONFLICT`
     */
    @Transactional
    fun add(
        vmId: String,
        subdomain: String,
        internalPort: Int,
    ): AddedDomain {
        // 로더가 읽은 VM은 차례를 기다리기 전의 값이다. 그사이 지워진 VM에 붙이면 기록을 지울 때가 지나 서브도메인이 계속 묶인다
        if (vmId !in vmService.internalIpsOf(setOf(vmId))) throw BusinessException(ErrorCode.CONFLICT)
        val used = domainRepository.countByVmId(vmId)
        if (used >= properties.perVmLimit) {
            throw BusinessException(
                ErrorCode.QUOTA_EXCEEDED,
                details = mapOf("limit" to properties.perVmLimit, "used" to used.toInt()),
            )
        }
        if (domainRepository.existsBySubdomain(subdomain)) throw BusinessException(ErrorCode.ALREADY_EXISTS)
        val saved = save(HttpsDomain(IdGenerator.subResourceId(SubResourceType.DOMAIN), vmId, subdomain, internalPort))
        return AddedDomain(saved, stateOf())
    }

    /** 반영에 실패했을 때 [add]로 저장한 기록만 지운다 */
    @Transactional
    fun revertAdd(added: AddedDomain) {
        domainRepository.deleteById(added.domain.id)
    }

    /**
     * 지금 DB 값에 보낸 칸만 바꾼다. 로더가 읽은 [loaded]는 차례를 기다리기 전의 값이라, 그대로 저장하면 그사이 바뀐 칸을 덮거나 지운 도메인이 되살아난다.
     *
     * @throws BusinessException 그사이 지워졌으면 404 `RESOURCE_NOT_FOUND`, 다른 도메인이 쓰는 서브도메인이면 409 `ALREADY_EXISTS`
     */
    @Transactional
    fun change(
        loaded: HttpsDomain,
        subdomain: String?,
        internalPort: Int?,
    ): ChangedDomain {
        val domain = find(loaded) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        // 자기 자신의 서브도메인을 그대로 보낸 경우는 겹침이 아니다
        if (subdomain != null && subdomain != domain.subdomain && domainRepository.existsBySubdomain(subdomain)) {
            throw BusinessException(ErrorCode.ALREADY_EXISTS)
        }
        val previous = DomainValues(domain.subdomain, domain.internalPort, domain.syncStatus)
        if (!domain.change(subdomain, internalPort)) return ChangedDomain(domain, previous = null, state = null)
        return ChangedDomain(save(domain), previous, stateOf())
    }

    /**
     * 반영에 실패했을 때 [change]로 바꾼 도메인만 수정 전 값으로 되돌린다.
     * 차례를 쥐고 있어 그사이 바뀔 일은 없지만, 잠금 연결이 끊겨 다른 요청이 먼저 바꿨으면 그 값을 덮지 않는다
     */
    @Transactional
    fun revertChange(changed: ChangedDomain) {
        val previous = changed.previous ?: return
        val current = find(changed.domain) ?: return
        if (current.subdomain != changed.domain.subdomain || current.internalPort != changed.domain.internalPort) {
            log.warn { "그사이 다른 요청이 바꾼 도메인이라 되돌리지 않는다: domainId=${current.id}" }
            return
        }
        current.restore(previous.subdomain, previous.internalPort, previous.syncStatus)
    }

    /** 지금 DB의 원하는 상태. [excludingId]를 넘기면 그 도메인을 뺀다 (지우기 전에 Infra에 먼저 보낼 상태) */
    @Transactional(readOnly = true)
    fun state(excludingId: String? = null): RouteState = stateOf(excludingId)

    /**
     * 반영된 도메인은 `synced`로, 라우트에서 뺀 도메인은 `pending`으로 바꾼다.
     * 삭제가 실패해 `deleting`에 남은 VM의 도메인이 `synced`로 보이지 않게 하려는 것이다
     */
    @Transactional
    fun recordSync(state: RouteState) {
        val routedIds = state.routedIds
        domainRepository.findAllByOrderByCreatedAtAscIdAsc().forEach {
            when (it.id) {
                in routedIds -> it.markSynced()
                in state.unroutedIds -> it.markUnrouted()
            }
        }
    }

    @Transactional
    fun delete(domainId: String) {
        domainRepository.deleteById(domainId)
    }

    @Transactional
    fun removeAll(vmId: String) {
        domainRepository.deleteAllByVmId(vmId)
    }

    private fun find(domain: HttpsDomain): HttpsDomain? =
        domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(domain.vmId).find { it.id == domain.id }

    private fun save(domain: HttpsDomain): HttpsDomain =
        try {
            domainRepository.saveAndFlush(domain)
        } catch (_: DataIntegrityViolationException) {
            // 차례 밖의 경로가 같은 이름을 먼저 잡은 경우
            throw BusinessException(ErrorCode.ALREADY_EXISTS)
        }

    private fun stateOf(excludingId: String? = null): RouteState {
        val domains = domainRepository.findAllByOrderByCreatedAtAscIdAsc().filter { it.id != excludingId }
        val internalIps = vmService.internalIpsOf(domains.map { it.vmId }.toSet())
        val (active, unrouted) = domains.partition { it.vmId in internalIps }
        return RouteState(
            routed = active.map { RoutedDomain(it, internalIps.getValue(it.vmId)) },
            unroutedIds = unrouted.map { it.id }.toSet(),
        )
    }
}
