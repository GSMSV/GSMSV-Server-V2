package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.response.CursorPageRequest
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AppEnvironmentQueryServiceTest {
    private val environmentRepository = mockk<AppEnvironmentRepository>()
    private val cellRepository = mockk<AppCellRepository>()
    private val permissions = mockk<PermissionsResolver>()
    private val query = AppEnvironmentQueryService(environmentRepository, cellRepository, permissions)
    private val actor = UserActor(USER_ID)
    private val app = App("app-5r8t2y6w3kqm", "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))

    @Test
    fun `환경 목록은 만든 오래된 순으로 커서 페이지를 나눈다`() {
        val oldest = environment("env-aaaaaaaa", 1)
        val newest = environment("env-bbbbbbbb", 2)
        every { environmentRepository.findAllByAppId(app.id) } returns listOf(newest, oldest)

        val page = query.list(app, CursorPageRequest(limit = 1))

        assertEquals(listOf(oldest.id), page.items.map { it.id })
        assertNotNull(page.nextCursor)
    }

    @Test
    fun `환경 상세는 서비스를 만든 순서로 칸을 담고 production 삭제 권한을 false로 고정한다`() {
        val production = environment("env-cccccccc", 1, name = "production")
        val web = AppService("service-aaaaaaaa", app, "웹", AppServiceType.WEB, AppServiceSource.Archive, initialCreatedAt = day(1))
        val worker = AppService("service-bbbbbbbb", app, "워커", AppServiceType.WORKER, AppServiceSource.Archive, initialCreatedAt = day(2))
        every { cellRepository.findAllByEnvironmentId(production.id) } returns
            listOf(AppCell.of(worker, production), AppCell.of(web, production))
        every { permissions.resolve(actor, app, listOf(Action.VIEW, Action.UPDATE, Action.DELETE)) } returns
            mapOf("view" to true, "update" to true, "delete" to true)

        val detail = query.get(actor, app, production)

        assertEquals(listOf(web.id, worker.id), detail.cells.map { it.serviceId })
        assertFalse(detail.cells.first { it.serviceId == web.id }.alwaysOn)
        assertTrue(detail.cells.first { it.serviceId == worker.id }.alwaysOn)
        assertEquals(512, detail.cells.first().memoryMb)
        assertFalse(detail.permissions.getValue("delete"))
    }

    @Test
    fun `production이 아닌 환경은 규칙표가 정한 실제 삭제 권한을 그대로 쓴다`() {
        val staging = environment("env-dddddddd", 1, name = "staging")
        every { cellRepository.findAllByEnvironmentId(staging.id) } returns emptyList()
        every { permissions.resolve(actor, app, listOf(Action.VIEW, Action.UPDATE, Action.DELETE)) } returns
            mapOf("view" to true, "update" to true, "delete" to true)

        val detail = query.get(actor, app, staging)

        assertTrue(detail.permissions.getValue("delete"))
    }

    private fun environment(
        id: String,
        day: Int,
        name: String = "env-$day",
    ) = AppEnvironment(id, app, name, initialCreatedAt = day(day))

    private fun day(day: Int): Instant = Instant.parse("2026-11-0${day}T00:00:00Z")

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
