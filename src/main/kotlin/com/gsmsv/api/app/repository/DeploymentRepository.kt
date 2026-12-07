package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface DeploymentRepository : JpaRepository<Deployment, String> {
    /** 하위 자원 로더용. open-in-view가 꺼져 있어 상세에 쓰는 단계를 함께 읽는다 */
    @EntityGraph(attributePaths = ["stepRows"])
    @Query("select deployment from Deployment deployment where deployment.id = :id")
    fun findWithStepsById(
        @Param("id") id: String,
    ): Deployment?

    /** 8.21 목록 한 장. 최신 순이고, 조건이 null이면 거르지 않는다 */
    @Query(
        """
        select deployment from Deployment deployment
        where deployment.appId = :appId
          and (:serviceId is null or deployment.serviceId = :serviceId)
          and (:environmentId is null or deployment.environmentId = :environmentId)
          and (:status is null or deployment.status = :status)
          and (cast(:cursorCreatedAt as Instant) is null
            or deployment.createdAt < :cursorCreatedAt
            or (deployment.createdAt = :cursorCreatedAt and deployment.id < :cursorId))
        order by deployment.createdAt desc, deployment.id desc
        """,
    )
    fun findPage(
        @Param("appId") appId: String,
        @Param("serviceId") serviceId: String?,
        @Param("environmentId") environmentId: String?,
        @Param("status") status: DeploymentStatus?,
        @Param("cursorCreatedAt") cursorCreatedAt: Instant?,
        @Param("cursorId") cursorId: String?,
        pageable: Pageable,
    ): List<Deployment>

    /** 칸의 기록을 최신 순으로 준다. 보관 개수를 넘는 것을 고르는 데 쓴다 */
    @Query(
        """
        select deployment from Deployment deployment
        where deployment.serviceId = :serviceId and deployment.environmentId = :environmentId
        order by deployment.createdAt desc, deployment.id desc
        """,
    )
    fun findAllInCellNewestFirst(
        @Param("serviceId") serviceId: String,
        @Param("environmentId") environmentId: String,
    ): List<Deployment>
}
