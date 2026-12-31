package com.gsmsv.api.database.repository

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.domain.DatabaseStatus
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/** id 조회는 [com.gsmsv.api.database.service.DatabaseResourceReader] 밖에서 부르지 않는다 (22번 규칙). */
interface DatabaseRepository : JpaRepository<Database, String> {
    fun findByIdAndDeletedAtIsNull(id: String): Database?

    fun findAllByDeletedAtIsNull(): List<Database>

    /** 삭제 표시된 행. [com.gsmsv.api.database.service.DeletedDatabaseResourceReader]만 부른다 (11.12) */
    fun findByIdAndDeletedAtIsNotNull(id: String): Database?

    fun findAllByDeletedAtIsNotNull(): List<Database>

    /** 백업 작업이 대상 DB를 고를 때만 쓴다. id로 찾는 길이 아니다 */
    fun findAllByStatusIn(statuses: Collection<DatabaseStatus>): List<Database>

    /**
     * 한도 사용량을 센다. 삭제가 끝나기 전(삭제 중·정지 유예)의 DB도 센다 (Contracts-V2 policies/quota.md 1장).
     * [excluded]에는 `failed`를 넘긴다. 발급에 실패한 DB는 공유 DB 서버에 남은 것을 지웠으므로 자리를 차지하지 않는다 (#223)
     */
    fun countByOwnerTypeAndOwnerIdAndStatusNotAndDeletedAtIsNull(
        ownerType: Database.OwnerType,
        ownerId: String,
        excluded: DatabaseStatus,
    ): Long

    fun countByOwnerTypeAndOwnerIdAndIsolationAndDeletedAtIsNull(
        ownerType: Database.OwnerType,
        ownerId: String,
        isolation: DatabaseIsolation,
    ): Long

    fun findAllByOwnerTypeAndOwnerIdInAndDeletedAtIsNull(
        ownerType: Database.OwnerType,
        ownerIds: Collection<String>,
    ): List<Database>

    /** 용량 측정이 대상 DB를 고를 때만 쓴다. id로 찾는 길이 아니다 */
    fun findAllByIsolationAndStatusInAndDeletedAtIsNull(
        isolation: DatabaseIsolation,
        statuses: Collection<DatabaseStatus>,
    ): List<Database>

    /** 만료 스케줄러가 처리할 DB를 고를 때만 쓴다. id로 찾는 길이 아니다 */
    fun findAllByIsolationAndStatusInAndExpiresAtLessThanEqualAndDeletedAtIsNull(
        isolation: DatabaseIsolation,
        statuses: Collection<DatabaseStatus>,
        dueBefore: Instant,
    ): List<Database>
}
