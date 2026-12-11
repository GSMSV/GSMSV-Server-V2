package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppEnvironment
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AppEnvironmentRepository : JpaRepository<AppEnvironment, String> {
    @Query("select environment from AppEnvironment environment where environment.app.id = :appId")
    fun findAllByAppId(
        @Param("appId") appId: String,
    ): List<AppEnvironment>

    @Query("select count(environment) from AppEnvironment environment where environment.app.id = :appId")
    fun countByAppId(
        @Param("appId") appId: String,
    ): Long

    /** 수정 시작 전에 동시 요청을 막는다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select environment from AppEnvironment environment where environment.id = :id")
    fun findForUpdate(
        @Param("id") id: String,
    ): AppEnvironment?

    @Modifying
    @Query("delete from AppEnvironment environment where environment.app.id = :appId")
    fun deleteAllByAppId(
        @Param("appId") appId: String,
    ): Int
}
