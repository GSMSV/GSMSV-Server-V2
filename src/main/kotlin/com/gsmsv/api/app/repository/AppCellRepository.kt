package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppOwnerType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AppCellRepository :
    JpaRepository<AppCell, AppCellId>,
    SubdomainAvailabilityRepository {
    @Query("select cell from AppCell cell where cell.service.id = :serviceId")
    fun findAllByServiceId(
        @Param("serviceId") serviceId: String,
    ): List<AppCell>

    /** 앱의 칸에 연결한 DB id. 앱을 연장할 때 함께 연장할 DB를 고른다 */
    @Query("select distinct cell.databaseId from AppCell cell where cell.appId = :appId and cell.databaseId is not null")
    fun findDatabaseIdsByAppId(
        @Param("appId") appId: String,
    ): List<String>

    /** 설정 수정 시작 전에 동시 요청을 막는다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select cell from AppCell cell where cell.id = :id")
    fun findForUpdate(
        @Param("id") id: AppCellId,
    ): AppCell?

    /** 소유자(개인·팀) 전체 앱의 칸 메모리 합계. 메모리 사용량 계산에 쓴다 */
    @Query(
        "select coalesce(sum(cell.memoryMb), 0) from AppCell cell " +
            "where cell.service.app.ownerType = :ownerType and cell.service.app.ownerId = :ownerId",
    )
    fun sumMemoryMbByOwner(
        @Param("ownerType") ownerType: AppOwnerType,
        @Param("ownerId") ownerId: String,
    ): Long

    /** 소유자(개인·팀) 전체 앱의 상시 실행 칸 수. 상시 실행 한도 계산에 쓴다 */
    @Query(
        "select count(cell) from AppCell cell " +
            "where cell.service.app.ownerType = :ownerType and cell.service.app.ownerId = :ownerId and cell.alwaysOn = true",
    )
    fun countAlwaysOnByOwner(
        @Param("ownerType") ownerType: AppOwnerType,
        @Param("ownerId") ownerId: String,
    ): Long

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
