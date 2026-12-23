package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.network.config.DefaultPortForwardProperties
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.vm.domain.Vm
import org.springframework.stereotype.Component
import kotlin.random.Random

/**
 * VM의 기본 포트(SSH·HTTP·SVC)에 쓸 외부·내부 포트를 정한다.
 *
 * **(미정)** 외부 포트 규칙(23번 4.12)은 인프라 담당이 정한다. 규칙이 정해지면 이 인터페이스의 구현만 바꾼다.
 */
interface DefaultPortPolicy {
    /**
     * [kinds]마다 외부·내부 포트를 정한다. [kinds]에 [PortForwardKind.CUSTOM]은 오지 않는다.
     *
     * @throws BusinessException 계산한 외부 포트가 이미 쓰는 번호와 겹치면 409 `CONFLICT`
     */
    fun allocate(
        vm: Vm,
        kinds: List<PortForwardKind>,
    ): List<DefaultPortForward>
}

/**
 * 규칙이 정해지기 전까지 쓰는 임시 구현. 설정의 기본 포트 범위에서 빈 번호를 무작위로 고른다.
 *
 * 노드·VMID로 계산하지 않아 「노드를 숨긴다」와 부딪히지 않는다. 고른 번호를 다른 요청이 먼저 잡으면 저장할 때 유니크 제약이 막는다.
 * 설정의 제외 포트([PortForwardProperties.excludedPorts])는 DB를 보기 전에 후보에서 뺀다.
 */
@Component
class RangeDefaultPortPolicy(
    private val repository: PortForwardRepository,
    private val properties: DefaultPortForwardProperties,
    private val portForwardProperties: PortForwardProperties,
) : DefaultPortPolicy {
    override fun allocate(
        vm: Vm,
        kinds: List<PortForwardKind>,
    ): List<DefaultPortForward> {
        require(PortForwardKind.CUSTOM !in kinds) { "기본 포트 종류가 아닙니다: ${PortForwardKind.CUSTOM}" }
        if (kinds.isEmpty()) return emptyList()

        val range = properties.externalPortRange
        val candidates =
            List(MAX_PICK_ATTEMPTS) { Random.nextInt(range.first, range.last + 1) }
                .distinct()
                .filterNot { it in portForwardProperties.excludedPorts }
        val used = if (candidates.isEmpty()) emptySet() else repository.findUsedExternalPorts(candidates).toSet()
        val free = candidates.filterNot { it in used }
        // 명세 5.9의 오류는 409 `CONFLICT`뿐이라, 빈 번호가 모자라도 계산한 포트가 겹친 것으로 알린다
        if (free.size < kinds.size) throw BusinessException(ErrorCode.CONFLICT)

        return kinds.zip(free) { kind, externalPort -> DefaultPortForward(kind, externalPort, internalPortOf(kind)) }
    }

    private fun internalPortOf(kind: PortForwardKind): Int =
        when (kind) {
            PortForwardKind.SSH -> properties.sshInternalPort
            PortForwardKind.HTTP -> properties.httpInternalPort
            PortForwardKind.SVC -> properties.svcInternalPort
            PortForwardKind.CUSTOM -> error("기본 포트 종류가 아닙니다: $kind")
        }

    private companion object {
        const val MAX_PICK_ATTEMPTS = 100
    }
}
