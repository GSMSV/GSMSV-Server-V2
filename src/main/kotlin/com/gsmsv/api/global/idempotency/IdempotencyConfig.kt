package com.gsmsv.api.global.idempotency

import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * [IdempotencyInterceptor]를 등록한다.
 *
 * WebMvcConfigurer라 `@WebMvcTest` 슬라이스에도 들어가는데, 슬라이스에는 DB 저장소가 없다. 그때는 등록하지 않는다.
 */
@Configuration(proxyBeanMethods = false)
class IdempotencyConfig(
    private val service: ObjectProvider<IdempotencyService>,
) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        service.ifAvailable?.let { registry.addInterceptor(IdempotencyInterceptor(it)) }
    }
}
