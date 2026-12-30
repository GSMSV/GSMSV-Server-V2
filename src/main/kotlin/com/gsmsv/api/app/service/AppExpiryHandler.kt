package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.lifecycle.ExpiringResourceHandler
import com.gsmsv.api.global.lifecycle.StopResult
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * 앱 만료 처리 (Contracts-V2 기능별 정책 8번, 원터치 배포 9장).
 *
 * 계약은 정지할 때 모든 서비스·환경을 멈추라고 한다. 앱을 멈추는 Infra 연동이 아직 없어 지금은 상태만 `suspended`로 바꿔
 * 배포 같은 사용자 동작을 막는다. 연동이 생기면 [stop]에서 멈춘다.
 */
@Component
class AppExpiryHandler(
    private val appRepository: AppRepository,
    private val commandService: AppCommandService,
) : ExpiringResourceHandler<App> {
    override val label: String = "앱"

    override fun findDue(dueBefore: Instant): List<App> = appRepository.findAllByExpiresAtLessThanEqual(dueBefore)

    // 연장·삭제 요청과 겹치지 않게 행을 잠가 읽는다
    override fun load(
        grn: String,
        action: Action,
    ): App = commandService.lockingLoad(SystemActor, grn, action)

    override fun suspend(resource: App) {
        resource.suspend()
        appRepository.saveAndFlush(resource)
    }

    override fun stop(
        resource: App,
        attempt: Int,
    ): StopResult = StopResult.STOPPED

    override fun delete(resource: App) {
        commandService.beginExpiryDeletion(resource)
    }
}
