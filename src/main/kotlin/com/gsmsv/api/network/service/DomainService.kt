package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.infra.network.HttpsRoute
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.network.config.HttpsDomainProperties
import com.gsmsv.api.network.domain.HttpsDomain
import com.gsmsv.api.network.dto.CreateDomainResponse
import com.gsmsv.api.network.dto.DomainLimits
import com.gsmsv.api.network.dto.DomainListResponse
import com.gsmsv.api.network.dto.DomainResponse
import com.gsmsv.api.network.dto.UpdateDomainResponse
import com.gsmsv.api.network.repository.HttpsDomainRepository
import com.gsmsv.api.network.repository.HttpsRouteLock
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.service.VmService
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * HTTPS 도메인 목록·연결·수정·삭제 (Network 5.10~5.13). 로더가 돌려준 [Vm]·[HttpsDomain]을 받으므로 권한 판단은 끝난 상태다.
 *
 * DB가 진실이다 (23번 9장). 연결할 때마다 DB의 활성 도메인 전체로 라우트 목록을 만들어 Go에 통째로 보낸다.
 */
@Service
class DomainService(
    private val domainRepository: HttpsDomainRepository,
    private val routeLock: HttpsRouteLock,
    private val vmService: VmService,
    private val networkInfraClient: NetworkInfraClient,
    private val properties: HttpsDomainProperties,
) {
    @Transactional(readOnly = true)
    fun list(vm: Vm): DomainListResponse =
        DomainListResponse(
            items = domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).map(::toResponse),
            limits = DomainLimits(perVm = properties.perVmLimit),
        )

    /**
     * 레코드를 먼저 저장해 서브도메인을 선점(유니크 제약)한 뒤 라우트 전체를 Go에 반영한다.
     *
     * 반영에 실패하면 예외가 트랜잭션을 되돌려 저장한 레코드도 사라진다 (명세 502 `GATEWAY_SYNC_FAILED`: 저장한 기록은 지운다).
     *
     * @throws BusinessException 예약어는 400 `VALIDATION_FAILED`, 내부 IP가 없으면 409 `VM_NO_INTERNAL_IP`,
     *   VM당 한도를 넘으면 422 `QUOTA_EXCEEDED`, 이미 쓰는 서브도메인이면 409 `ALREADY_EXISTS`, 반영 실패는 502·503
     */
    @Transactional
    fun create(
        vm: Vm,
        subdomain: String,
        internalPort: Int,
    ): CreateDomainResponse {
        requireNotReserved(subdomain)
        if (vm.internalIp == null) throw BusinessException(ErrorCode.VM_NO_INTERNAL_IP)

        routeLock.lock()
        val used = domainRepository.countByVmId(vm.id)
        if (used >= properties.perVmLimit) {
            throw BusinessException(
                ErrorCode.QUOTA_EXCEEDED,
                details = mapOf("limit" to properties.perVmLimit, "used" to used.toInt()),
            )
        }
        if (domainRepository.existsBySubdomain(subdomain)) throw BusinessException(ErrorCode.ALREADY_EXISTS)

        val domain =
            try {
                domainRepository.saveAndFlush(
                    HttpsDomain(IdGenerator.subResourceId(SubResourceType.DOMAIN), vm.id, subdomain, internalPort),
                )
            } catch (_: DataIntegrityViolationException) {
                // 잠금 밖의 경로(예: 수정)가 같은 이름을 먼저 잡은 경우
                throw BusinessException(ErrorCode.ALREADY_EXISTS)
            }

        syncAllRoutes()
        return CreateDomainResponse(id = domain.id, url = urlOf(domain.subdomain), syncStatus = domain.syncStatus.wire)
    }

    /**
     * 서브도메인이나 내부 포트를 바꾸고 라우트 전체를 Go에 다시 반영한다 (5.12). 보내지 않았거나 `null`인 칸은 그대로 둔다.
     * [domain]은 하위 자원 로더(부모 VM GRN + 도메인 id)를 통과한 값이다. 서브도메인을 바꿔도 id는 그대로다.
     *
     * 바뀐 게 없으면 반영하지 않고 지금 값을 돌려준다. 반영에 실패하면 트랜잭션이 되돌아가 수정 전 값이 남는다.
     *
     * @throws BusinessException 바꿀 칸이 없거나 예약어면 400 `VALIDATION_FAILED`, 다른 도메인이 쓰는 서브도메인이면 409 `ALREADY_EXISTS`,
     *   반영 실패는 502·503
     */
    @Transactional
    fun update(
        domain: HttpsDomain,
        subdomain: String?,
        internalPort: Int?,
    ): UpdateDomainResponse {
        // `{}`뿐 아니라 모든 칸이 null인 본문도 막는다. 두 칸 모두 지울 수 없는 값이라 null은 "보내지 않음"이다
        if (subdomain == null && internalPort == null) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("subdomain", "서브도메인이나 내부 포트 중 하나는 보내야 합니다."))),
            )
        }
        subdomain?.let(::requireNotReserved)
        routeLock.lock()
        // 자기 자신의 서브도메인을 그대로 보낸 경우는 겹침이 아니다
        if (subdomain != null && subdomain != domain.subdomain && domainRepository.existsBySubdomain(subdomain)) {
            throw BusinessException(ErrorCode.ALREADY_EXISTS)
        }
        val current =
            if (domain.change(subdomain, internalPort)) {
                // 로더가 읽은 값은 이 트랜잭션 밖의 엔티티라 병합한다. 돌려받은 영속 엔티티를 라우트 반영이 같은 객체로 읽어 상태를 바꾼다
                val saved =
                    try {
                        domainRepository.saveAndFlush(domain)
                    } catch (_: DataIntegrityViolationException) {
                        // 잠금 밖의 경로가 같은 이름을 먼저 잡은 경우
                        throw BusinessException(ErrorCode.ALREADY_EXISTS)
                    }
                syncAllRoutes()
                saved
            } else {
                domain
            }
        return UpdateDomainResponse(
            id = current.id,
            url = urlOf(current.subdomain),
            internalPort = current.internalPort,
            syncStatus = current.syncStatus.wire,
        )
    }

    /**
     * 도메인을 지우고 남은 활성 도메인 전체로 라우트를 교체한다 (5.13). [domain]은 하위 자원 로더를 통과한 값이다.
     *
     * 지운 라우트만 빼 달라고 하지 않고 전체를 다시 보내므로, 게이트웨이에 지운 라우트가 남지 않는다.
     * 반영에 실패하면 트랜잭션이 되돌아가 기록도 남는다 (502 `GATEWAY_SYNC_FAILED`: 서버가 저장한 기록을 되돌린다).
     *
     * @throws BusinessException 반영 실패는 502·503
     */
    @Transactional
    fun delete(domain: HttpsDomain) {
        routeLock.lock()
        domainRepository.delete(domain)
        domainRepository.flush()
        syncAllRoutes()
    }

    /**
     * DB의 활성 도메인 전체로 라우트를 다시 보낸다. VM 삭제가 그 VM의 라우트를 회수할 때 부른다.
     * 삭제 중인 VM은 활성 목록에서 빠지므로([VmService.internalIpsOf]) 그 VM의 라우트가 사라진다.
     *
     * 반영 실패는 부르는 쪽이 받아 처리한다(VM 삭제는 작업을 실패로 남긴다). 그래서 이 예외로 바깥 트랜잭션을 되돌리게 표시하지 않는다.
     *
     * @throws BusinessException 반영 실패는 502 `GATEWAY_SYNC_FAILED`, 503 `UPSTREAM_UNAVAILABLE`
     */
    @Transactional(noRollbackFor = [BusinessException::class])
    fun resyncRoutes() {
        routeLock.lock()
        syncAllRoutes()
    }

    /** 지워진 VM의 도메인 기록을 지워 서브도메인을 다시 쓸 수 있게 한다. 라우트는 VM 삭제가 먼저 회수한다 */
    @Transactional
    fun removeAllOf(vm: Vm) {
        domainRepository.deleteAllByVmId(vm.id)
    }

    /**
     * DB의 활성 도메인 전체로 라우트를 교체하고, 반영된 도메인을 `synced`로 바꾼다.
     * 라우트에서 뺀 도메인은 `pending`으로 바꾼다. 삭제가 실패해 `deleting`에 남은 VM의 도메인이 `synced`로 보이지 않게 하려는 것이다
     */
    private fun syncAllRoutes() {
        val domains = domainRepository.findAllByOrderByCreatedAtAscIdAsc()
        val internalIps = vmService.internalIpsOf(domains.map { it.vmId }.toSet())
        // 지워졌거나 내부 IP가 없는 VM의 도메인은 라우트에서 뺀다
        val (active, unrouted) = domains.partition { it.vmId in internalIps }
        val routes =
            active.map {
                HttpsRoute(id = it.id, host = hostOf(it.subdomain), upstream = "${internalIps.getValue(it.vmId)}:${it.internalPort}")
            }
        networkInfraClient.syncHttpsRoutes(routes)
        active.forEach { it.markSynced() }
        unrouted.forEach { it.markUnrouted() }
    }

    private fun requireNotReserved(subdomain: String) {
        if (subdomain in properties.reservedSubdomains) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("subdomain", "예약어는 서브도메인으로 쓸 수 없습니다."))),
            )
        }
    }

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
}
