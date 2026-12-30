package com.gsmsv.api.vm.config

import com.gsmsv.api.infra.config.InfraProfiles
import com.gsmsv.api.vm.service.Ipv4
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.validation.annotation.Validated

/**
 * 새 VM을 둘 곳을 고르는 설정 (Contracts-V2 `policies/kotlin-go-boundary.md` 4장: 노드·VM 번호·내부 IP는 Server가 고른다).
 *
 * 내부 IP 대역은 운영 정보라 환경 변수로만 받는다. `@ConfigurationPropertiesScan`이 항상 묶기 때문에 빈 문자열을 기본으로 두고,
 * 실제 Infra를 쓰는 프로필에서는 [VmPlacementConfig]가 비어 있으면 기동을 실패시킨다.
 * 대역은 Infra 설정의 내부 대역 안이어야 한다. 밖이면 Infra가 VM 만들기를 400으로 거절한다.
 */
@Validated
@ConfigurationProperties("gsmsv.vm.placement")
data class VmPlacementProperties(
    /** VM에 줄 내부 IP의 처음과 끝(IPv4, 둘 다 포함) */
    val internalIpFirst: String = "",
    val internalIpLast: String = "",
    /** Proxmox VM 번호 후보의 처음과 끝(둘 다 포함). Proxmox는 100 이상만 받는다 */
    @field:Min(100) @field:Max(999_999_999) val vmidFirst: Int = 10_000,
    @field:Min(100) @field:Max(999_999_999) val vmidLast: Int = 99_999,
    /** 노드 할당 상한 (Contracts-V2 `policies/quota.md` 1장). CPU는 물리 코어 수의 배수(논리 스레드 수가 아니다), SSD는 풀 용량의 비율이다 */
    @field:Positive val cpuOvercommit: Double = 2.0,
    @field:Positive @field:Max(1) val ssdUsableRatio: Double = 0.8,
    /** 노드마다 VM에 주지 않고 남겨 둘 RAM(MiB). 운영 인프라 몫이 정해지기 전까지는 0이다 (quota.md 2장 미정) */
    @field:PositiveOrZero val reservedMemoryMb: Long = 0,
) {
    // 범위가 뒤집혀 있으면 VM을 만들 때가 아니라 기동할 때 드러나게 한다
    @get:AssertTrue(message = "gsmsv.vm.placement.vmid-first가 vmid-last보다 크다")
    val isVmidRangeValid: Boolean
        get() = vmidFirst <= vmidLast
}

/** 내부 IP 대역 (IPv4, 양 끝 포함). 형식이 틀리면 기동에 실패한다 */
data class VmAddressRange(
    val first: String,
    val last: String,
) {
    init {
        require(Ipv4.toLong(first) <= Ipv4.toLong(last)) { "내부 IP 대역의 처음이 끝보다 뒤에 있습니다." }
    }
}

@Configuration
class VmPlacementConfig {
    @Bean
    @Profile(InfraProfiles.REAL)
    fun vmAddressRange(properties: VmPlacementProperties): VmAddressRange {
        require(properties.internalIpFirst.isNotBlank() && properties.internalIpLast.isNotBlank()) {
            "gsmsv.vm.placement.internal-ip-first·last(VM_INTERNAL_IP_FIRST·LAST)가 비어 있습니다."
        }
        return VmAddressRange(properties.internalIpFirst, properties.internalIpLast)
    }

    /** 모의 Infra 프로필은 실제 망이 없으므로, 비어 있으면 문서용 대역(RFC 5737)을 쓴다 */
    @Bean
    @Profile(InfraProfiles.MOCK)
    fun mockVmAddressRange(properties: VmPlacementProperties): VmAddressRange =
        VmAddressRange(
            properties.internalIpFirst.ifBlank { "192.0.2.10" },
            properties.internalIpLast.ifBlank { "192.0.2.250" },
        )
}
