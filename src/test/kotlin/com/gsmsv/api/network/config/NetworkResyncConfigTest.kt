package com.gsmsv.api.network.config

import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.infra.health.FakeInfraHealthClient
import com.gsmsv.api.infra.health.InfraHealthClient
import com.gsmsv.api.network.repository.NetworkResyncStateRepository
import com.gsmsv.api.network.service.NetworkResyncPoller
import com.gsmsv.api.network.service.NetworkResyncService
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.scheduling.config.FixedDelayTask
import org.springframework.scheduling.config.ScheduledTaskHolder
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NetworkResyncConfigTest {
    @EnableConfigurationProperties(NetworkResyncProperties::class)
    class PropertiesConfig

    // application.yml의 값이 그대로 읽히는지도 함께 본다
    private val runner =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PropertiesConfig::class.java, NetworkResyncConfig::class.java)
            .withBean(NetworkResyncService::class.java, { mockk() })
            .withBean(InfraHealthClient::class.java, { FakeInfraHealthClient() })
            .withBean(NetworkResyncStateRepository::class.java, { mockk() })
            .withBean(SessionAdvisoryLock::class.java, { mockk() })

    @Test
    fun `기본 설정으로 30초마다 확인하고 10분마다 전체를 보낸다`() {
        runner.run { context ->
            assertNotNull(context.getBean(NetworkResyncPoller::class.java))
            assertEquals(Duration.ofMinutes(10), context.getBean(NetworkResyncProperties::class.java).interval)
            val tasks = context.getBeansOfType(ScheduledTaskHolder::class.java).values.flatMap { it.scheduledTasks }
            assertEquals(Duration.ofSeconds(30), (tasks.single().task as FixedDelayTask).intervalDuration)
        }
    }

    @Test
    fun `끄면 폴러를 만들지 않고, 간격이 0이면 기동에 실패한다`() {
        runner.withPropertyValues("gsmsv.network.resync.enabled=false").run { context ->
            assertTrue(context.getBeansOfType(NetworkResyncPoller::class.java).isEmpty())
        }
        runner.withPropertyValues("gsmsv.network.resync.interval=0s").run { context -> assertNotNull(context.startupFailure) }
    }
}
