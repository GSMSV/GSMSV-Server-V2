package com.gsmsv.api.global.config

import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.Decision
import com.gsmsv.api.global.authorization.DenialReason
import com.gsmsv.api.global.authorization.UserActor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Configuration
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 실제 `application.yml`의 로그 설정으로 콘솔에 찍힌 줄을 본다. */
@ExtendWith(OutputCaptureExtension::class)
class RequestIdLogPatternTest {
    @Configuration(proxyBeanMethods = false)
    class EmptyConfig

    @Test
    fun `거부 로그 줄에 응답 헤더와 같은 request_id가 찍힌다`(output: CapturedOutput) {
        SpringApplicationBuilder(EmptyConfig::class.java).web(WebApplicationType.NONE).run().use {
            val response = MockHttpServletResponse()
            RequestIdFilter().doFilter(MockHttpServletRequest(), response) { _, _ ->
                AuthorizationAuditLogger().recordDenial(
                    UserActor("user-a1b2c3d4e5f6"),
                    Action.VIEW,
                    "grn:team-c3d4e5f6g7h8:vm-k3m9x2p7q4ta",
                    Decision.NotFound,
                    DenialReason.NO_RELATION,
                )
            }

            val line = output.out.lines().single { "reason=NO_RELATION" in it }
            assertTrue(line.contains("[${response.getHeader(RequestIdFilter.HEADER)}] "), line)
            assertEquals(1, line.split("req-").size - 1, line)
        }
    }
}
