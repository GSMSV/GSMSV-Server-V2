package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AppCellRepository :
    JpaRepository<AppCell, AppCellId>,
    SubdomainAvailabilityRepository {
    @Query("select cell from AppCell cell where cell.service.id = :serviceId")
    fun findAllByServiceId(
        @Param("serviceId") serviceId: String,
    ): List<AppCell>

    @Query("select cell from AppCell cell where cell.environment.id = :environmentId")
    fun findAllByEnvironmentId(
        @Param("environmentId") environmentId: String,
    ): List<AppCell>

    @Query("select cell from AppCell cell where cell.service.id = :serviceId and cell.environment.name = :environmentName")
    fun findByServiceIdAndEnvironmentName(
        @Param("serviceId") serviceId: String,
        @Param("environmentName") environmentName: String,
    ): AppCell?

    @Query("select (count(cell) > 0) from AppCell cell where cell.productionSubdomain = :name")
    override fun existsByName(
        @Param("name") name: String,
    ): Boolean
}
