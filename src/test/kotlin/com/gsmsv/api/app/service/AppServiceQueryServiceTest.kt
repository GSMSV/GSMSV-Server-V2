package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.ServiceSourceResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppServiceRepository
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppServiceQueryServiceTest {
    private val serviceRepository = mockk<AppServiceRepository>()
    private val cellRepository = mockk<AppCellRepository>()
    private val permissions = mockk<PermissionsResolver>()
    private val query = AppServiceQueryService(serviceRepository, cellRepository, permissions)
    private val actor = UserActor(USER_ID)
    private val app = App("app-5r8t2y6w3kqm", "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))

    @Test
    fun `서비스 목록은 만든 오래된 순으로 커서 페이지를 나눈다`() {
        val oldest = service("service-aaaaaaaa", 1)
        val middle = service("service-bbbbbbbb", 2)
        val newest = service("service-cccccccc", 3)
        every { serviceRepository.findAllByAppId(app.id) } returns listOf(newest, oldest, middle)

        val first = query.list(app, CursorPageRequest(limit = 2))
        assertEquals(listOf(oldest.id, middle.id), first.items.map { it.id })
        assertNotNull(first.nextCursor)

        val second = query.list(app, CursorPageRequest(cursor = first.nextCursor, limit = 2))
        assertEquals(listOf(newest.id), second.items.map { it.id })
        assertNull(second.nextCursor)
    }

    @Test
    fun `서비스 목록 응답의 소스는 종류별로 다른 필드를 담는다`() {
        val githubService =
            AppService(
                "service-dddddddd",
                app,
                "backend",
                AppServiceType.WEB,
                AppServiceSource.Github("ghc-5r8t2y6w3kqm", "example/repo", "backend", listOf("backend/**")),
            )
        every { serviceRepository.findAllByAppId(app.id) } returns listOf(githubService)

        val item = query.list(app, CursorPageRequest()).items.single()
        val source = item.source as ServiceSourceResponse.Github

        assertEquals("github", source.type)
        assertEquals("ghc-5r8t2y6w3kqm", source.connectionId)
        assertEquals("example/repo", source.repo)
        assertEquals(listOf("backend/**"), source.watchPaths)
    }

    @Test
    fun `서비스 상세는 production 칸의 서브도메인과 실제 permissions를 담는다`() {
        val web = AppService("service-eeeeeeee", app, "웹", AppServiceType.WEB, AppServiceSource.Archive, initialIsPublic = true)
        val production = app.environments.single()
        val cell = AppCell.of(web, production, "hello-app")
        every { cellRepository.findByServiceIdAndEnvironmentName(web.id, "production") } returns cell
        every { permissions.resolve(actor, app, listOf(Action.VIEW, Action.UPDATE, Action.DELETE)) } returns permissionMap()

        val detail = query.get(actor, app, web)

        assertEquals("hello-app", detail.subdomain)
        assertEquals(permissionMap(), detail.permissions)
        assertEquals(true, detail.isPublic)
    }

    @Test
    fun `production 칸이 없으면 서브도메인은 null이다`() {
        val worker = AppService("service-ffffffff", app, "워커", AppServiceType.WORKER, AppServiceSource.Archive)
        every { cellRepository.findByServiceIdAndEnvironmentName(worker.id, "production") } returns null
        every { permissions.resolve(actor, app, listOf(Action.VIEW, Action.UPDATE, Action.DELETE)) } returns permissionMap()

        val detail = query.get(actor, app, worker)

        assertNull(detail.subdomain)
    }

    private fun service(
        id: String,
        day: Int,
    ) = AppService(
        id,
        app,
        "서비스",
        AppServiceType.WORKER,
        AppServiceSource.Archive,
        initialCreatedAt = Instant.parse("2026-11-0${day}T00:00:00Z"),
    )

    private fun permissionMap() = mapOf("view" to true, "update" to true, "delete" to false)

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
