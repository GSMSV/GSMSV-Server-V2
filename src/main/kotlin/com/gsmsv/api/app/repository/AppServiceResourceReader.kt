package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.grn.SubResourceType
import org.springframework.stereotype.Repository

@Repository
class AppServiceResourceReader(
    private val repository: AppServiceRepository,
) : SubResourceReader<AppService> {
    override val type: SubResourceType = SubResourceType.SERVICE

    override fun findById(id: String): AppService? = repository.findById(id).orElse(null)
}
