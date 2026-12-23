package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSourceType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AppServiceRepository : JpaRepository<AppService, String> {
    @EntityGraph(attributePaths = ["app"])
    fun findAllBySourceTypeAndRepo(
        sourceType: AppServiceSourceType,
        repo: String,
    ): List<AppService>

    fun findAllByAppId(appId: String): List<AppService>

    fun countByAppId(appId: String): Long

    /** 수정·삭제 시작 전에 동시 요청을 막는다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select service from AppService service where service.id = :id")
    fun findForUpdate(
        @Param("id") id: String,
    ): AppService?

    fun existsByAppIdAndName(
        appId: String,
        name: String,
    ): Boolean
}
