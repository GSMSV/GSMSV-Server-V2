package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppService
import org.springframework.data.jpa.repository.JpaRepository

interface AppServiceRepository : JpaRepository<AppService, String> {
    fun findAllByAppId(appId: String): List<AppService>

    fun existsByAppIdAndName(
        appId: String,
        name: String,
    ): Boolean
}
