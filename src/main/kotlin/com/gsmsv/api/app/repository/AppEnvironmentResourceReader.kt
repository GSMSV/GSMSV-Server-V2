package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.grn.SubResourceType
import org.springframework.stereotype.Repository

@Repository
class AppEnvironmentResourceReader(
    private val repository: AppEnvironmentRepository,
) : SubResourceReader<AppEnvironment> {
    override val type: SubResourceType = SubResourceType.ENVIRONMENT

    override fun findById(id: String): AppEnvironment? = repository.findById(id).orElse(null)
}
