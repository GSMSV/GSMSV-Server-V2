package com.gsmsv.api.network.service

import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.network.domain.HttpsDomain
import com.gsmsv.api.network.repository.HttpsDomainRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/** HTTPS 도메인 하위 자원 조회 포트. 부모 VM이 요청과 같은지는 `SubResourceLoader`가 확인한다. */
@Component
class DomainResourceReader(
    private val repository: HttpsDomainRepository,
) : SubResourceReader<HttpsDomain> {
    override val type: SubResourceType = SubResourceType.DOMAIN

    @Transactional(readOnly = true)
    override fun findById(id: String): HttpsDomain? = repository.findById(id).orElse(null)
}
