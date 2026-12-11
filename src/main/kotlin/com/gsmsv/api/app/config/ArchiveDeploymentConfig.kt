package com.gsmsv.api.app.config

import com.gsmsv.api.app.storage.ArchiveStorage
import com.gsmsv.api.app.storage.LocalFileArchiveStorage
import com.gsmsv.api.global.config.UploadSizeLimit
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod

@Configuration(proxyBeanMethods = false)
class ArchiveDeploymentConfig {
    @Bean
    @ConditionalOnMissingBean(ArchiveStorage::class)
    fun archiveStorage(properties: ArchiveDeploymentProperties): ArchiveStorage = LocalFileArchiveStorage(properties.directory)

    @Bean
    fun archiveUploadSizeLimit(properties: ArchiveDeploymentProperties) =
        UploadSizeLimit(HttpMethod.POST, Regex("^/api/v2/apps/[^/]+/services/[^/]+/envs/[^/]+/archive/?$"), properties.maxFileSize)
}
