package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.grn.SubResourceType
import org.springframework.stereotype.Repository

@Repository
class DeploymentResourceReader(
    private val repository: DeploymentRepository,
) : SubResourceReader<Deployment> {
    override val type: SubResourceType = SubResourceType.DEPLOYMENT

    override fun findById(id: String): Deployment? = repository.findWithStepsById(id)
}
