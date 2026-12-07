package com.gsmsv.api.app.config

import com.gsmsv.api.app.crypto.AppRegistryAuthCipher
import com.gsmsv.api.app.crypto.AppVariableCipher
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

    /** 키는 환경 변수로만 받는다. 설정하지 않으면 빈이 없고, 비밀 변수 저장만 503이다 (일반 변수는 그대로 쓴다) */
    @Bean
    @ConditionalOnProperty("gsmsv.app.variable-encryption-key")
    fun appVariableCipher(
        @Value("\${gsmsv.app.variable-encryption-key}") key: String,
    ): AppVariableCipher = AppVariableCipher(key)
}
