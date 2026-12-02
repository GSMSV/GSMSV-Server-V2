package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSourceType
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository

interface AppServiceRepository : JpaRepository<AppService, String> {
    @EntityGraph(attributePaths = ["app"])
    fun findAllBySourceTypeAndRepo(
        sourceType: AppServiceSourceType,
        repo: String,
    ): List<AppService>

    fun findAllByAppId(appId: String): List<AppService>

    fun existsByAppIdAndName(
        appId: String,
        name: String,
    ): Boolean
}
