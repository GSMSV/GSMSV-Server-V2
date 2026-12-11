package com.gsmsv.api.team.repository

import com.gsmsv.api.team.domain.Team
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface TeamRepository : JpaRepository<Team, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select team from Team team where team.id = :teamId")
    fun findForUpdate(
        @Param("teamId") teamId: String,
    ): Team?

    @Query("select team from Team team where team.id = :id")
    fun findByIdForUpdate(
        @Param("id") id: String,
    ): Team?

    @Query(
        value =
            """
            select t.* from teams t
            where (:status is null or t.status = :status)
              and (:cursorCreatedAt is null
                or t.created_at < :cursorCreatedAt
                or (t.created_at = :cursorCreatedAt and t.id < :cursorId))
            order by t.created_at desc, t.id desc
            """,
        nativeQuery = true,
    )
    fun findAdminPage(
        @Param("status") status: String?,
        @Param("cursorCreatedAt") cursorCreatedAt: Instant?,
        @Param("cursorId") cursorId: String?,
        pageable: Pageable,
    ): List<Team>

    @Query(
        """
        select team from Team team
        where team.id in :teamIds
          and (:cursorCreatedAt is null
            or team.createdAt < :cursorCreatedAt
            or (team.createdAt = :cursorCreatedAt and team.id < :cursorId))
        order by team.createdAt desc, team.id desc
        """,
    )
    fun findPageByIds(
        @Param("teamIds") teamIds: Collection<String>,
        @Param("cursorCreatedAt") cursorCreatedAt: Instant?,
        @Param("cursorId") cursorId: String?,
        pageable: Pageable,
    ): List<Team>
}
