package com.gsmsv.api.team.repository

import com.gsmsv.api.team.domain.TeamInvitation
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface TeamInvitationRepository : JpaRepository<TeamInvitation, String> {
    @Query("select invitation from TeamInvitation invitation where invitation.tokenHash = :tokenHash")
    fun findByTokenHash(
        @Param("tokenHash") tokenHash: String,
    ): TeamInvitation?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        "select invitation from TeamInvitation invitation where invitation.teamId = :teamId and invitation.acceptedAt is null and invitation.canceledAt is null",
    )
    fun findPendingByTeamIdForUpdate(
        @Param("teamId") teamId: String,
    ): List<TeamInvitation>

    fun saveAndFlush(entity: TeamInvitation): TeamInvitation

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findByTeamIdAndEmailAndAcceptedAtIsNullAndCanceledAtIsNull(
        teamId: String,
        email: String,
    ): TeamInvitation?

    /** 커서 시각은 null이면 PostgreSQL이 타입을 알 수 없어(`could not determine data type`) cast로 알려 준다 */
    @Query(
        """
        select i from TeamInvitation i
        where i.teamId = :teamId and i.acceptedAt is null and i.canceledAt is null and i.expiresAt > :now
          and (cast(:cursorTime as Instant) is null or i.sentAt < :cursorTime or (i.sentAt = :cursorTime and i.id < :cursorId))
        order by i.sentAt desc, i.id desc
        """,
    )
    fun findActivePage(
        @Param("teamId") teamId: String,
        @Param("now") now: Instant,
        @Param("cursorTime") cursorTime: Instant?,
        @Param("cursorId") cursorId: String?,
        pageable: Pageable,
    ): List<TeamInvitation>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findByIdAndTeamId(
        id: String,
        teamId: String,
    ): TeamInvitation?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from TeamInvitation i where i.tokenHash = :tokenHash")
    fun findByTokenHashForUpdate(
        @Param("tokenHash") tokenHash: String,
    ): TeamInvitation?
}
