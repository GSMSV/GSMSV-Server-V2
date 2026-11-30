package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppOwnerType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AppRepository : JpaRepository<App, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select app from App app where app.id = :id")
    fun findForUpdate(
        @Param("id") id: String,
    ): App?

    fun countByOwnerTypeAndOwnerId(
        ownerType: AppOwnerType,
        ownerId: String,
    ): Long

    fun findAllByOwnerTypeAndOwnerIdIn(
        ownerType: AppOwnerType,
        ownerIds: Collection<String>,
    ): List<App>
}
