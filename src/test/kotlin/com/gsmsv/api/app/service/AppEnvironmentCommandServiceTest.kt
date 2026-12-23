package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.dto.EnvironmentDetailResponse
import com.gsmsv.api.app.dto.UpdateEnvironmentRequest
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppEnvironmentResourceReader
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.Optional
import kotlin.test.assertEquals

class AppEnvironmentCommandServiceTest {
    private val appRepository = mockk<AppRepository>()
    private val memberships = mockk<TeamMembershipReader>()
    private val loader = ServiceResourceLoader(AuthorizationPolicy(memberships), mockk<AuthorizationAuditLogger>(relaxed = true))
    private val subResourceLoader = SubResourceLoader(loader)
    private val appReader = AppResourceReader(appRepository)
    private val environmentRepository = mockk<AppEnvironmentRepository>()
    private val environmentReader = AppEnvironmentResourceReader(environmentRepository)
    private val queryService = mockk<AppEnvironmentQueryService>()
    private val service = AppEnvironmentCommandService(subResourceLoader, appReader, environmentReader, environmentRepository, queryService)
    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val environment = AppEnvironment(ENV_ID, app, "production")

    init {
        every { appRepository.findById(APP_ID) } returns Optional.of(app)
        every { environmentRepository.findForUpdate(ENV_ID) } returns environment
        every { environmentRepository.saveAndFlush(any()) } answers { firstArg() }
        every { queryService.get(any(), any(), any()) } returns mockk<EnvironmentDetailResponse>()
    }

    @Test
    fun `보낸 필드만 바꾼다`() {
        service.update(UserActor(USER_ID), GRN, ENV_ID, UpdateEnvironmentRequest(autoDeploy = false))

        assertEquals(false, environment.autoDeploy)
        assertEquals(null, environment.branch)
        assertEquals(false, environment.waitForCi)
    }

    @Test
    fun `브랜치·CI 기다리기도 함께 바꿀 수 있다`() {
        service.update(UserActor(USER_ID), GRN, ENV_ID, UpdateEnvironmentRequest(branch = "develop", waitForCi = true))

        assertEquals("develop", environment.branch)
        assertEquals(true, environment.waitForCi)
        verify { environmentRepository.saveAndFlush(environment) }
    }

    @Test
    fun `공백뿐인 브랜치는 VALIDATION_FAILED다`() {
        val error =
            assertThrows<BusinessException> { service.update(UserActor(USER_ID), GRN, ENV_ID, UpdateEnvironmentRequest(branch = "  ")) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    @Test
    fun `아무 필드도 보내지 않으면 VALIDATION_FAILED다`() {
        val error = assertThrows<BusinessException> { service.update(UserActor(USER_ID), GRN, ENV_ID, UpdateEnvironmentRequest()) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val ENV_ID = "env-6b1n5m9k"
        const val GRN = "grn:$USER_ID:$APP_ID"
    }
}
