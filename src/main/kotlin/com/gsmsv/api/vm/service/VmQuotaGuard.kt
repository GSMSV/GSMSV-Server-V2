package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.config.QuotaProperties
import com.gsmsv.api.global.config.ResourceQuota
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.springframework.stereotype.Component

/**
 * VM 할당량 검사 (Contracts-V2 `policies/quota.md` 3·4장). 생성(4.3·4.4)과 사양 변경(4.12)이 같이 쓴다.
 *
 * 부르는 쪽은 `vm:create` 잠금([com.gsmsv.api.global.lock.AdvisoryLock])을 잡은 트랜잭션 안에서 부른다. 그래야 두 요청이 같은 여유를 함께 쓰지 못한다.
 * 개인 VM은 1인 한도, 팀 VM은 팀 할당량으로 센다. 관리자의 개인 VM은 부르는 쪽이 검사를 건너뛴다.
 */
@Component
class VmQuotaGuard(
    private val vmService: VmService,
    private val quotaProperties: QuotaProperties,
) {
    /**
     * [owner]가 [requested]만큼 더 쓸 수 있는지 본다. [requested]가 0인 자원은 세지 않는다 (사양 변경에서 늘리지 않는 자원).
     *
     * @throws BusinessException 늘리려는 자원을 이미 한도보다 많이 쓰면 422 `OVER_QUOTA_LEGACY`,
     *   지금 쓰는 양 + [requested]가 한도를 넘으면 422 `QUOTA_EXCEEDED`. 세 자원은 따로 센다
     */
    fun check(
        owner: Owner,
        requested: VmSpecRequest,
    ) {
        val (scope, limit, used) =
            when (owner) {
                is Owner.User -> Triple(SCOPE_PERSONAL, quotaProperties.personal, vmService.personalUsage(owner.id))
                is Owner.Team -> Triple(SCOPE_TEAM, quotaProperties.team, vmService.teamUsage(owner.id))
            }
        val legacy = exceeded(limit, used, requested, VmUsage(0, 0, 0))
        val over = exceeded(limit, used, requested, VmUsage(requested.vcpu, requested.ramGib, requested.ssdGib))
        val (code, resources) =
            when {
                legacy.isNotEmpty() -> ErrorCode.OVER_QUOTA_LEGACY to legacy
                over.isNotEmpty() -> ErrorCode.QUOTA_EXCEEDED to over
                else -> return
            }
        throw BusinessException(
            code,
            details =
                mapOf(
                    "scope" to scope,
                    "limit" to VmRules.specMap(limit.vcpu, limit.ramGib, limit.ssdGib),
                    "used" to VmRules.specMap(used.vcpu, used.ramGib, used.ssdGib),
                    "requested" to VmRules.specMap(requested.vcpu, requested.ramGib, requested.ssdGib),
                    "exceeded" to resources,
                ),
            // 같은 code를 DB·포트 개수 한도도 쓰므로 기본 문구("개수 한도")를 VM 문구로 바꾼다
            message = if (code == ErrorCode.QUOTA_EXCEEDED) "VM 자원 한도를 초과했습니다." else code.message,
        )
    }

    /** [requested]가 있는 자원 중 `used + added`가 한도를 넘는 것 */
    private fun exceeded(
        limit: ResourceQuota,
        used: VmUsage,
        requested: VmSpecRequest,
        added: VmUsage,
    ): List<String> =
        buildList {
            if (requested.vcpu > 0 && used.vcpu + added.vcpu > limit.vcpu) add("vcpu")
            if (requested.ramGib > 0 && used.ramGib + added.ramGib > limit.ramGib) add("ram_gb")
            if (requested.ssdGib > 0 && used.ssdGib + added.ssdGib > limit.ssdGib) add("ssd_gb")
        }

    private companion object {
        const val SCOPE_PERSONAL = "personal"
        const val SCOPE_TEAM = "team"
    }
}
