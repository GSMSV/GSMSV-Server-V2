package com.gsmsv.api.app.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeploymentModelTest {
    @Test
    fun `압축 파일 배포는 CI·승인이 필요 없고 나머지 단계는 대기다`() {
        val deployment = deployment(DeploymentTrigger.ARCHIVE, archiveKey = "$ID.zip")

        assertEquals(
            listOf(NOT_REQUIRED, NOT_REQUIRED, PENDING, PENDING, PENDING),
            deployment.steps.map { it.status },
        )
    }

    @Test
    fun `단계는 ci approval build pre_deploy deploy 순서다`() {
        val deployment = deployment(DeploymentTrigger.CONSOLE, commitSha = SHA)

        assertEquals(listOf("ci", "approval", "build", "pre_deploy", "deploy"), deployment.steps.map { it.name.value })
    }

    @Test
    fun `GitHub 소스 콘솔 배포는 빌드를 기다린다`() {
        val deployment = deployment(DeploymentTrigger.CONSOLE, commitSha = SHA)

        assertEquals(
            listOf(NOT_REQUIRED, NOT_REQUIRED, PENDING, PENDING, PENDING),
            deployment.steps.map { it.status },
        )
    }

    @Test
    fun `이미지 소스 콘솔 배포는 빌드하지 않는다`() {
        val deployment = deployment(DeploymentTrigger.CONSOLE, image = "registry.example.com/app:1.0")

        assertEquals(
            listOf(NOT_REQUIRED, NOT_REQUIRED, NOT_REQUIRED, PENDING, PENDING),
            deployment.steps.map { it.status },
        )
    }

    @Test
    fun `시작하지 않은 단계는 빌더와 시각과 소요 시간이 없다`() {
        val step = deployment(DeploymentTrigger.ARCHIVE, archiveKey = "$ID.zip").steps.first()

        assertNull(step.builder)
        assertNull(step.startedAt)
        assertNull(step.finishedAt)
        assertNull(step.durationSeconds)
    }

    private fun deployment(
        trigger: DeploymentTrigger,
        archiveKey: String? = null,
        commitSha: String? = null,
        image: String? = null,
    ) = Deployment(
        id = ID,
        appId = "app-5r8t2y6w3kqm",
        serviceId = "service-6b1n5m9k",
        environmentId = "env-6b1n5m9k",
        trigger = trigger,
        archiveKey = archiveKey,
        createdBy = "user-a1b2c3d4e5f6",
        commitSha = commitSha,
        image = image,
    )

    private companion object {
        const val ID = "deployment-8q4n6c3v"
        const val SHA = "3f2a9c1e7b4d6a8f0e2c4b6d8a0f1e3c5b7d9a1f"
        val PENDING = DeploymentStepStatus.PENDING
        val NOT_REQUIRED = DeploymentStepStatus.NOT_REQUIRED
    }
}
