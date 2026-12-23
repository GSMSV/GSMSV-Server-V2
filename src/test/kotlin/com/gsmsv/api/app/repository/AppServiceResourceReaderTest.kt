package com.gsmsv.api.app.repository

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.Optional
import kotlin.test.assertEquals

class AppServiceResourceReaderTest {
    private val apps = mockk<AppRepository>()
    private val services = mockk<AppServiceRepository>()
    private val appReader = AppResourceReader(apps)
    private val serviceReader = AppServiceResourceReader(services)
    private val loader =
        SubResourceLoader(
            ServiceResourceLoader(AuthorizationPolicy(mockk<TeamMembershipReader>()), mockk<AuthorizationAuditLogger>(relaxed = true)),
        )
    private val first = App("app-5r8t2y6w3kqm", "첫 앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val second = App("app-7qz3m8k2x5ra", "둘째 앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val child = AppService("service-7qz3m8k2", second, "웹", AppServiceType.WEB, AppServiceSource.Archive)

    @Test
    fun `서비스 하위 자원은 실제 부모 앱에서만 조회한다`() {
        every { apps.findById(first.id) } returns Optional.of(first)
        every { apps.findById(second.id) } returns Optional.of(second)
        every { services.findById(child.id) } returns Optional.of(child)

        val wrongParent =
            assertThrows<BusinessException> {
                loader.load(UserActor(USER_ID), GrnParser.format(USER_ID, first.id), child.id, Action.VIEW, appReader, serviceReader)
            }
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, wrongParent.errorCode)

        val loaded = loader.load(UserActor(USER_ID), GrnParser.format(USER_ID, second.id), child.id, Action.VIEW, appReader, serviceReader)
        assertEquals(second.id, loaded.parent.id)
        assertEquals(child.id, loaded.child.id)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
