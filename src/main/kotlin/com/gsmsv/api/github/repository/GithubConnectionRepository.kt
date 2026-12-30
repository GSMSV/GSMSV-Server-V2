package com.gsmsv.api.github.repository

import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.github.domain.GithubConnectionOwnerType
import com.gsmsv.api.github.domain.GithubConnectionStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface GithubConnectionRepository : JpaRepository<GithubConnection, String> {
    fun findAllByOwnerTypeAndOwnerId(
        ownerType: GithubConnectionOwnerType,
        ownerId: String,
    ): List<GithubConnection>

    /** 같은 소유자의 같은 설치 연결(유니크 제약의 상대편)을 찾는다. 자기 자신은 [excludingId]로 뺀다 */
    fun findFirstByOwnerTypeAndOwnerIdAndInstallationIdAndIdNot(
        ownerType: GithubConnectionOwnerType,
        ownerId: String,
        installationId: String,
        excludingId: String,
    ): GithubConnection?

    /** 5분 안에 끝나지 않은 연결 시도를 `failed`로 돌린다. 바꾼 행 개수를 돌려준다 */
    @Modifying
    @Query(
        """
        update GithubConnection c
        set c.status = :failed, c.updatedAt = :now
        where c.status = :connecting and c.updatedAt < :cutoff
        """,
    )
    fun failStaleConnecting(
        @Param("connecting") connecting: GithubConnectionStatus,
        @Param("failed") failed: GithubConnectionStatus,
        @Param("cutoff") cutoff: Instant,
        @Param("now") now: Instant,
    ): Int
}
