package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.app.storage.ArchiveStorage
import com.gsmsv.api.app.storage.BuildLogStorage
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Instant

class DeploymentRetentionServiceTest {
    private val deploymentRepository = mockk<DeploymentRepository>()
    private val archiveStorage = mockk<ArchiveStorage>(relaxed = true)
    private val buildLogStorage = mockk<BuildLogStorage>(relaxed = true)
    private val service = DeploymentRetentionService(deploymentRepository, archiveStorage, buildLogStorage)

    @BeforeEach
    fun setUp() {
        TransactionSynchronizationManager.initSynchronization()
        justRun { deploymentRepository.flush() }
        justRun { deploymentRepository.deleteAll(any<List<Deployment>>()) }
    }

    @AfterEach
    fun tearDown() {
        TransactionSynchronizationManager.clearSynchronization()
    }

    @Test
    fun `10개 이하면 아무것도 지우지 않는다`() {
        every { deploymentRepository.findAllInCellNewestFirst(SERVICE_ID, ENV_ID) } returns deployments(10)

        service.trim(SERVICE_ID, ENV_ID)

        verify(exactly = 0) { deploymentRepository.deleteAll(any<List<Deployment>>()) }
    }

    @Test
    fun `11번째가 생기면 상태와 관계없이 가장 오래된 기록을 지우고 커밋 뒤에 파일을 지운다`() {
        val newestFirst = deployments(11)
        val oldest = newestFirst.last()
        every { deploymentRepository.findAllInCellNewestFirst(SERVICE_ID, ENV_ID) } returns newestFirst

        service.trim(SERVICE_ID, ENV_ID)

        verify { deploymentRepository.deleteAll(listOf(oldest)) }
        // 커밋 전에는 파일을 지우지 않는다 (롤백되면 남아 있어야 한다)
        verify(exactly = 0) { archiveStorage.delete(any()) }
        verify(exactly = 0) { buildLogStorage.delete(any()) }

        TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }

        verify { archiveStorage.delete("${oldest.id}.zip") }
        verify { buildLogStorage.delete(oldest.id) }
    }

    @Test
    fun `파일 하나를 못 지워도 나머지 기록의 파일은 지운다`() {
        val newestFirst = deployments(12)
        val (second, first) = newestFirst.takeLast(2)
        every { deploymentRepository.findAllInCellNewestFirst(SERVICE_ID, ENV_ID) } returns newestFirst
        every { archiveStorage.delete("${second.id}.zip") } throws IllegalStateException("디스크 오류")

        service.trim(SERVICE_ID, ENV_ID)
        TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }

        verify { buildLogStorage.delete(first.id) }
        verify { archiveStorage.delete("${first.id}.zip") }
    }

    private fun deployments(count: Int): List<Deployment> =
        (count downTo 1).map { index ->
            val id = "deployment-${"%08d".format(index).replace('0', 'a').replace('1', 'b')}"
            Deployment(
                id = id,
                appId = "app-5r8t2y6w3kqm",
                serviceId = SERVICE_ID,
                environmentId = ENV_ID,
                trigger = DeploymentTrigger.ARCHIVE,
                archiveKey = "$id.zip",
                createdBy = "user-a1b2c3d4e5f6",
                initialCreatedAt = Instant.parse("2026-11-01T00:00:00Z").plusSeconds(index.toLong()),
            )
        }

    private companion object {
        const val SERVICE_ID = "service-6b1n5m9k"
        const val ENV_ID = "env-6b1n5m9k"
    }
}
