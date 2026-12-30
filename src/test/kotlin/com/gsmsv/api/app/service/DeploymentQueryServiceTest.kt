package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.app.storage.BuildLogStorage
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.response.Cursor
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.core.io.ByteArrayResource
import org.springframework.data.domain.PageRequest
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class DeploymentQueryServiceTest {
    private val deploymentRepository = mockk<DeploymentRepository>()
    private val buildLogStorage = mockk<BuildLogStorage>()
    private val userService = mockk<UserService>()
    private val service = DeploymentQueryService(deploymentRepository, buildLogStorage, userService)

    private val app = App(APP_ID, "앱", Owner.User(ME), ME, Instant.parse("2027-01-01T00:00:00Z"))

    @Test
    fun `목록은 조건과 커서를 넘기고 한 장의 보낸 사람 이름을 한 번에 찾는다`() {
        val console = deployment("deployment-8q4n6c3v", DeploymentTrigger.CONSOLE, createdBy = ME, commitSha = SHA)
        val archive = deployment("deployment-3k7m1q5z", DeploymentTrigger.ARCHIVE, createdBy = LEFT_USER, archiveKey = "a.zip")
        val cursor = Cursor(Instant.parse("2026-11-05T00:00:00Z"), "deployment-9z9z9z9z")
        every {
            deploymentRepository.findPage(
                APP_ID,
                SERVICE_ID,
                null,
                DeploymentStatus.QUEUED,
                cursor.createdAt,
                cursor.id,
                PageRequest.of(0, 3),
            )
        } returns listOf(console, archive)
        every { userService.findActiveNamesByIds(setOf(ME, LEFT_USER)) } returns mapOf(ME to "홍길동")

        val page =
            service.list(
                app,
                DeploymentFilter(serviceId = SERVICE_ID, status = DeploymentStatus.QUEUED),
                CursorPageRequest(cursor.encode(), 2),
            )

        assertNull(page.nextCursor)
        val (first, second) = page.items
        assertEquals("console", first.trigger)
        assertEquals(SHA, first.commit?.sha)
        assertNull(first.commit?.message)
        assertNull(first.commit?.branch)
        assertEquals("홍길동", first.sender.gsmsvName)
        assertNull(first.sender.githubLogin)
        assertNull(first.skipReason)
        assertNull(second.commit)
        // 탈퇴한 사용자는 이름이 없다
        assertNull(second.sender.gsmsvName)
        verify(exactly = 1) { userService.findActiveNamesByIds(any()) }
    }

    @Test
    fun `한 장을 넘으면 다음 커서를 주고 넘친 기록의 사용자는 찾지 않는다`() {
        val newer = deployment("deployment-8q4n6c3v", DeploymentTrigger.ARCHIVE, createdBy = ME, archiveKey = "a.zip")
        val older = deployment("deployment-3k7m1q5z", DeploymentTrigger.ARCHIVE, createdBy = LEFT_USER, archiveKey = "b.zip")
        every { deploymentRepository.findPage(APP_ID, null, null, null, null, null, PageRequest.of(0, 2)) } returns listOf(newer, older)
        every { userService.findActiveNamesByIds(setOf(ME)) } returns mapOf(ME to "홍길동")

        val page = service.list(app, DeploymentFilter(), CursorPageRequest(limit = 1))

        assertEquals(listOf(newer.id), page.items.map { it.id })
        assertEquals(Cursor(newer.createdAt, newer.id).encode(), page.nextCursor)
    }

    @Test
    fun `상세는 단계와 이미지를 담고 승인은 null이다`() {
        val deployment = deployment("deployment-8q4n6c3v", DeploymentTrigger.CONSOLE, createdBy = ME, image = IMAGE)
        every { userService.findActiveNamesByIds(setOf(ME)) } returns mapOf(ME to "홍길동")

        val detail = service.get(deployment)

        assertEquals(IMAGE, detail.image)
        assertNull(detail.commit)
        assertNull(detail.approval)
        assertEquals(listOf("ci", "approval", "build", "pre_deploy", "deploy"), detail.steps.map { it.name })
        assertEquals("not_required", detail.steps.single { it.name == "build" }.status)
        assertEquals("pending", detail.steps.single { it.name == "deploy" }.status)
    }

    @Test
    fun `빌드 로그는 저장소에서 찾고 없으면 null이다`() {
        val deployment = deployment("deployment-8q4n6c3v", DeploymentTrigger.ARCHIVE, createdBy = ME, archiveKey = "a.zip")
        val log = ByteArrayResource("log".toByteArray())
        every { buildLogStorage.find(deployment.id) } returns log

        assertSame(log, assertNotNull(service.findBuildLog(deployment)))

        every { buildLogStorage.find(deployment.id) } returns null
        assertNull(service.findBuildLog(deployment))
    }

    private fun deployment(
        id: String,
        trigger: DeploymentTrigger,
        createdBy: String,
        archiveKey: String? = null,
        commitSha: String? = null,
        image: String? = null,
    ) = Deployment(
        id = id,
        appId = APP_ID,
        serviceId = SERVICE_ID,
        environmentId = "env-6b1n5m9k",
        trigger = trigger,
        archiveKey = archiveKey,
        createdBy = createdBy,
        commitSha = commitSha,
        image = image,
        initialCreatedAt = Instant.parse("2026-11-02T09:00:00Z"),
    )

    private companion object {
        const val ME = "user-a1b2c3d4e5f6"
        const val LEFT_USER = "user-z9y8x7w6v5t4"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val SERVICE_ID = "service-6b1n5m9k"
        const val SHA = "3f2a9c1e7b4d6a8f0e2c4b6d8a0f1e3c5b7d9a1f"
        const val IMAGE = "registry.example.com/app:1.0"
    }
}
