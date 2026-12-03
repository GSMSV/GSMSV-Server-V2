package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppServiceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 개인 앱 한도와 사용량. 다른 도메인은 앱 repository 대신 이 service로 받는다 */
@Service
class AppQuotaService(
    private val appRepository: AppRepository,
    private val cellRepository: AppCellRepository,
    private val serviceRepository: AppServiceRepository,
) {
    /** 앱 개수·칸 메모리·상시 실행 칸은 삭제가 끝날 때까지 센다 (Contracts-V2 `policies/quota.md` 1장). */
    @Transactional(readOnly = true)
    fun personalUsage(userId: String): AppQuotaUsage =
        usage(AppOwnerType.USER, userId, AppQuota.PERSONAL_COUNT, AppQuota.PERSONAL_MEMORY_MIB, AppQuota.PERSONAL_ALWAYS_ON)

    @Transactional(readOnly = true)
    fun teamUsage(teamId: String): AppQuotaUsage =
        usage(AppOwnerType.TEAM, teamId, AppQuota.TEAM_COUNT, AppQuota.TEAM_MEMORY_MIB, AppQuota.TEAM_ALWAYS_ON)

    private fun usage(
        ownerType: AppOwnerType,
        ownerId: String,
        countLimit: Long,
        memoryLimitMib: Long,
        alwaysOnLimit: Long,
    ): AppQuotaUsage =
        AppQuotaUsage(
            countUsed = appRepository.countByOwnerTypeAndOwnerId(ownerType, ownerId),
            countLimit = countLimit,
            memoryUsedMib = cellRepository.countByOwner(ownerType, ownerId) * AppCell.DEFAULT_MEMORY_MIB,
            memoryLimitMib = memoryLimitMib,
            // 워커는 production 칸에서만 기본으로 돈다. 그래서 워커 서비스 수가 그대로 상시 실행 칸 수다
            alwaysOnUsed = serviceRepository.countByOwnerAndType(ownerType, ownerId, AppServiceType.WORKER),
            alwaysOnLimit = alwaysOnLimit,
        )
}

data class AppQuotaUsage(
    val countUsed: Long,
    val countLimit: Long,
    val memoryUsedMib: Long,
    val memoryLimitMib: Long,
    val alwaysOnUsed: Long,
    val alwaysOnLimit: Long,
)

/** 앱 한도 (Contracts-V2 `services/one-touch-deploy.md` 8장) */
internal object AppQuota {
    const val PERSONAL_COUNT = 2L
    const val TEAM_COUNT = 4L
    const val TEAM_MEMORY_MIB = 4096L
    const val TEAM_ALWAYS_ON = 2L

    // 개인 메모리 할당량 합계 2 GiB
    const val PERSONAL_MEMORY_MIB = 2048L
    const val PERSONAL_ALWAYS_ON = 1L

    // 앱당 서비스 개수 한도. 소유자 전체가 아니라 앱 하나를 기준으로 센다 (app-service.yaml)
    const val SERVICES_PER_APP = 5L
}
