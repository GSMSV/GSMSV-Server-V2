package com.gsmsv.api.network.config

import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.infra.health.InfraHealthClient
import com.gsmsv.api.network.repository.NetworkResyncStateRepository
import com.gsmsv.api.network.service.NetworkResyncPoller
import com.gsmsv.api.network.service.NetworkResyncService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import java.util.concurrent.Executors

/** 재전송은 `gsmsv.network.resync.enabled=false`로 끌 수 있다 (Infra 호출을 세는 테스트 등) */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class NetworkResyncConfig {
    /**
     * 전체 재전송은 대상 수만큼 Infra를 불러 오래 걸릴 수 있다. 스레드가 하나인 공용 스케줄러를 붙들면 다른 폴러가 멈추므로 전용 스레드에서 돌린다.
     * 실행기는 빈으로 두지 않는다. 빈으로 두면 Spring Boot가 기본 실행기를 만들지 않는다
     */
    @Bean
    @ConditionalOnProperty("gsmsv.network.resync.enabled", havingValue = "true", matchIfMissing = true)
    fun networkResyncPoller(
        resyncService: NetworkResyncService,
        healthClient: InfraHealthClient,
        stateRepository: NetworkResyncStateRepository,
        sessionLock: SessionAdvisoryLock,
        properties: NetworkResyncProperties,
    ) = NetworkResyncPoller(
        resyncService,
        healthClient,
        stateRepository,
        sessionLock,
        properties,
        Executors.newSingleThreadExecutor { Thread(it, "network-resync").apply { isDaemon = true } },
    )
}
