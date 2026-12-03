package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppServiceRepository
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class AppQuotaServiceTest {
    private val appRepository = mockk<AppRepository>()
    private val cellRepository = mockk<AppCellRepository>()
    private val serviceRepository = mockk<AppServiceRepository>()
    private val quotaService = AppQuotaService(appRepository, cellRepository, serviceRepository)

    @Test
    fun `개인 사용량은 칸 수에 512 MiB를 곱하고 워커 서비스 수를 상시 실행으로 센다`() {
        every { appRepository.countByOwnerTypeAndOwnerId(AppOwnerType.USER, USER_ID) } returns 1
        every { cellRepository.countByOwner(AppOwnerType.USER, USER_ID) } returns 3
        every { serviceRepository.countByOwnerAndType(AppOwnerType.USER, USER_ID, AppServiceType.WORKER) } returns 1

        val usage = quotaService.personalUsage(USER_ID)

        assertEquals(1, usage.countUsed)
        assertEquals(2, usage.countLimit)
        assertEquals(3 * 512L, usage.memoryUsedMib)
        assertEquals(2048, usage.memoryLimitMib)
        assertEquals(1, usage.alwaysOnUsed)
        assertEquals(1, usage.alwaysOnLimit)
    }

    @Test
    fun `팀 사용량은 팀 한도를 쓴다`() {
        every { appRepository.countByOwnerTypeAndOwnerId(AppOwnerType.TEAM, TEAM_ID) } returns 2
        every { cellRepository.countByOwner(AppOwnerType.TEAM, TEAM_ID) } returns 0
        every { serviceRepository.countByOwnerAndType(AppOwnerType.TEAM, TEAM_ID, AppServiceType.WORKER) } returns 0

        val usage = quotaService.teamUsage(TEAM_ID)

        assertEquals(4, usage.countLimit)
        assertEquals(4096, usage.memoryLimitMib)
        assertEquals(2, usage.alwaysOnLimit)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
    }
}
