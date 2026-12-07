package com.gsmsv.api.app.config

import com.gsmsv.api.app.storage.BuildLogStorage
import com.gsmsv.api.app.storage.LocalFileBuildLogStorage
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class BuildLogConfig {
    @Bean
    @ConditionalOnMissingBean(BuildLogStorage::class)
    fun buildLogStorage(properties: BuildLogProperties): BuildLogStorage =
        LocalFileBuildLogStorage(properties.directory, properties.maxSize)
}
