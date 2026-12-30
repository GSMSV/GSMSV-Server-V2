package com.gsmsv.api.user.config

import com.gsmsv.api.global.config.UploadSizeLimit
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod

@Configuration
@EnableConfigurationProperties(ProfileImageProperties::class)
class ProfileImageConfig {
    @Bean
    fun profileImageUploadSizeLimit(properties: ProfileImageProperties) =
        UploadSizeLimit(HttpMethod.PUT, Regex("^/api/v2/users/me/profile-image/?$"), properties.maxFileSize)
}
