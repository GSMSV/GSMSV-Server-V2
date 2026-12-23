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

    /**
     * 상태·커서가 null이면 그 조건을 보지 않는다.
     * 커서 시각은 null이면 PostgreSQL이 타입을 알 수 없어(`could not determine data type`) cast로 알려 준다
     */
    @Query(
        value =
            """
            select t.* from teams t
            where (:status is null or t.status = :status)
              and (cast(:cursorCreatedAt as timestamptz) is null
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

    /** 커서 시각을 cast하는 이유는 [findAdminPage]와 같다 */
    @Query(
        """
        select team from Team team
        where team.id in :teamIds
          and (cast(:cursorCreatedAt as Instant) is null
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
