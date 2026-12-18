package com.gsmsv.api.network.service

import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.repository.PortForwardRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/** 포트포워딩 하위 자원 조회 포트. 부모 VM이 요청과 같은지는 `SubResourceLoader`가 확인한다. */
@Component
class PortForwardResourceReader(
    private val repository: PortForwardRepository,
) : SubResourceReader<PortForward> {
    override val type: SubResourceType = SubResourceType.PORT_FORWARD

    @Transactional(readOnly = true)
    override fun findById(id: String): PortForward? = repository.findById(id).orElse(null)
}
