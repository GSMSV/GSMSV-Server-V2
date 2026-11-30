package com.gsmsv.api.app.config

import com.gsmsv.api.app.crypto.AppRegistryAuthCipher
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class AppCryptoConfig {
    @Bean
    @ConditionalOnProperty("gsmsv.app.registry-auth-encryption-key")
    fun appRegistryAuthCipher(
        @Value("\${gsmsv.app.registry-auth-encryption-key}") key: String,
    ): AppRegistryAuthCipher = AppRegistryAuthCipher(key)
}
