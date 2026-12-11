package com.gsmsv.api.team.repository

import com.gsmsv.api.team.domain.TeamDissolutionChild
import org.springframework.data.jpa.repository.JpaRepository

interface TeamDissolutionChildRepository : JpaRepository<TeamDissolutionChild, String> {
    fun findAllByParentOperationId(parentOperationId: String): List<TeamDissolutionChild>
}
