package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppOwnerType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface AppRepository : JpaRepository<App, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select app from App app where app.id = :id")
    fun findForUpdate(
        @Param("id") id: String,
    ): App?

    /** 만료 스케줄러가 처리할 앱을 고를 때만 쓴다. id로 찾는 길이 아니다 */
    fun findAllByExpiresAtLessThanEqual(dueBefore: Instant): List<App>

    fun countByOwnerTypeAndOwnerId(
        ownerType: AppOwnerType,
        ownerId: String,
    ): Long

    fun findAllByOwnerTypeAndOwnerIdIn(
        ownerType: AppOwnerType,
        ownerIds: Collection<String>,
    ): List<App>
}
