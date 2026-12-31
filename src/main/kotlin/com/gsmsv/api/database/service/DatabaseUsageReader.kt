package com.gsmsv.api.database.service

import com.gsmsv.api.database.repository.DatabaseStorageUsageRepository
import com.gsmsv.api.global.authorization.Owner
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * DB 사용 용량(GiB) 조회 포트. 응답의 `storage`를 채운다.
 * 값은 [DatabaseStorageMonitor]가 마지막으로 잰 것이고, 아직 재지 않았으면 0이다.
 */
interface DatabaseUsageReader {
    fun usedGib(databaseId: String): Double

    /** 소유자가 가진 공유형 DB 전체의 사용 용량 */
    fun ownerUsedGib(owner: Owner): Double

    /** 아직 재지 않았으면 `null`이다. 이때 용량 0은 "측정 전"이라는 뜻이다 (계약 3.15) */
    fun ownerUsageUpdatedAt(owner: Owner): Instant?
}

@Component
class StoredDatabaseUsageReader(
    private val repository: DatabaseStorageUsageRepository,
) : DatabaseUsageReader {
    override fun usedGib(databaseId: String): Double = toGib(repository.findUsedBytes(databaseId) ?: 0)

    override fun ownerUsedGib(owner: Owner): Double = toGib(repository.sumByOwner(owner).usedBytes)

    override fun ownerUsageUpdatedAt(owner: Owner): Instant? = repository.sumByOwner(owner).measuredAt

    private fun toGib(bytes: Long): Double = bytes / BYTES_PER_GIB

    private companion object {
        const val BYTES_PER_GIB = 1024.0 * 1024 * 1024
    }
}
