package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppVariable
import com.gsmsv.api.app.domain.AppVariableId
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AppVariableRepository : JpaRepository<AppVariable, AppVariableId> {
    @Query(
        "select variable from AppVariable variable " +
            "where variable.id.serviceId = :serviceId and variable.id.environmentId = :environmentId order by variable.id.name",
    )
    fun findAllByCell(
        @Param("serviceId") serviceId: String,
        @Param("environmentId") environmentId: String,
    ): List<AppVariable>

    /** 칸 합계 크기 검사용. 바꿀 변수 자신은 빼고 센다 */
    @Query(
        "select coalesce(sum(variable.sizeBytes), 0) from AppVariable variable " +
            "where variable.id.serviceId = :serviceId and variable.id.environmentId = :environmentId and variable.id.name <> :name",
    )
    fun sumSizeBytesExcept(
        @Param("serviceId") serviceId: String,
        @Param("environmentId") environmentId: String,
        @Param("name") name: String,
    ): Long
}
