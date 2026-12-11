package com.gsmsv.api.app

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.Deployment
import com.gsmsv.api.app.domain.DeploymentStatus
import com.gsmsv.api.app.domain.DeploymentStepName
import com.gsmsv.api.app.domain.DeploymentStepStatus
import com.gsmsv.api.app.domain.DeploymentTrigger
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.app.repository.DeploymentRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.grn.SubResourceType
import jakarta.persistence.EntityManager
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class DeploymentPersistenceTest
    @Autowired
    constructor(
        private val apps: AppRepository,
        private val services: AppServiceRepository,
        private val cells: AppCellRepository,
        private val deployments: DeploymentRepository,
        private val entityManager: EntityManager,
    ) {
        @Test
        fun `배포 기록을 저장하고 서비스가 지워지면 함께 지운다`() {
            val app = saveApp()
            val service = saveService(app)
            val deployment = deployments.saveAndFlush(deploymentOf(app, service, app.environments.single().id))
            entityManager.clear()

            val loaded = deployments.findById(deployment.id).orElseThrow()
            assertEquals(DeploymentStatus.QUEUED, loaded.status)
            assertEquals(DeploymentTrigger.ARCHIVE, loaded.trigger)
            assertEquals(app.id, loaded.parentId)

            services.delete(services.findById(service.id).orElseThrow())
            services.flush()
            entityManager.clear()
            assertFalse(deployments.existsById(deployment.id))
        }

        @Test
        fun `콘솔 배포 기록은 커밋이나 이미지 하나를 함께 저장한다`() {
            val app = saveApp()
            val service = saveService(app)
            val environmentId = app.environments.single().id
            val deployment = deployments.saveAndFlush(consoleDeploymentOf(app, service, environmentId, commitSha = "a".repeat(40)))
            entityManager.clear()

            val loaded = deployments.findById(deployment.id).orElseThrow()
            assertEquals(DeploymentTrigger.CONSOLE, loaded.trigger)
            assertEquals("a".repeat(40), loaded.commitSha)
            assertEquals(null, loaded.image)
        }

        @Test
        fun `커밋과 이미지가 모두 없는 콘솔 배포 기록은 DB가 막는다`() {
            val app = saveApp()
            val service = saveService(app)
            val environmentId = app.environments.single().id

            // EntityManager로 직접 실행한 쿼리는 Spring 예외 변환을 거치지 않아 Hibernate 예외가 그대로 나온다
            val error =
                assertThrows<ConstraintViolationException> {
                    entityManager
                        .createNativeQuery(
                            "INSERT INTO app_deployments (id, app_id, service_id, environment_id, trigger_type, status, created_by, " +
                                "created_at, updated_at) VALUES (?, ?, ?, ?, 'CONSOLE', 'QUEUED', ?, now(), now())",
                        ).setParameter(1, IdGenerator.subResourceId(SubResourceType.DEPLOYMENT))
                        .setParameter(2, app.id)
                        .setParameter(3, service.id)
                        .setParameter(4, environmentId)
                        .setParameter(5, USER_ID)
                        .executeUpdate()
                }

            assertTrue(error.message.orEmpty().contains("chk_app_deployments_console_target"))
        }

        @Test
        fun `서비스와 다른 앱을 가리키는 배포 기록은 저장할 수 없다`() {
            val app = saveApp()
            val other = saveApp()
            val service = saveService(app)

            assertThrows<DataIntegrityViolationException> {
                deployments.saveAndFlush(deploymentOf(other, service, app.environments.single().id))
            }
        }

        @Test
        fun `배포 기록을 만들면 다섯 단계를 함께 저장하고 로더용 조회가 단계까지 읽는다`() {
            val app = saveApp()
            val service = saveService(app)
            val deployment = deployments.saveAndFlush(deploymentOf(app, service, app.environments.single().id))
            entityManager.clear()

            val loaded = deployments.findWithStepsById(deployment.id)!!
            entityManager.clear()

            assertEquals(DeploymentStepName.entries, loaded.steps.map { it.name })
            assertEquals(DeploymentStepStatus.NOT_REQUIRED, loaded.steps.first { it.name == DeploymentStepName.CI }.status)
            assertEquals(DeploymentStepStatus.PENDING, loaded.steps.first { it.name == DeploymentStepName.BUILD }.status)
        }

        @Test
        fun `목록은 최신 순이고 칸·상태로 거르며 커서 뒤부터 읽는다`() {
            val app = saveApp()
            val service = saveService(app)
            val other = saveService(app, "워커")
            val environmentId = app.environments.single().id
            val oldest = deployments.save(deploymentOf(app, service, environmentId, Instant.parse("2026-11-01T00:00:00Z")))
            val middle = deployments.save(deploymentOf(app, other, environmentId, Instant.parse("2026-11-02T00:00:00Z")))
            val newest = deployments.save(deploymentOf(app, service, environmentId, Instant.parse("2026-11-03T00:00:00Z")))
            deployments.flush()

            val all = deployments.findPage(app.id, null, null, null, null, null, PageRequest.of(0, 10))
            assertEquals(listOf(newest.id, middle.id, oldest.id), all.map { it.id })

            val byService =
                deployments.findPage(
                    app.id,
                    service.id,
                    environmentId,
                    DeploymentStatus.QUEUED,
                    null,
                    null,
                    PageRequest.of(0, 10),
                )
            assertEquals(listOf(newest.id, oldest.id), byService.map { it.id })

            val afterCursor = deployments.findPage(app.id, null, null, null, newest.createdAt, newest.id, PageRequest.of(0, 10))
            assertEquals(listOf(middle.id, oldest.id), afterCursor.map { it.id })

            val failed = deployments.findPage(app.id, null, null, DeploymentStatus.FAILED, null, null, PageRequest.of(0, 10))
            assertEquals(emptyList(), failed)

            assertEquals(listOf(newest.id, oldest.id), deployments.findAllInCellNewestFirst(service.id, environmentId).map { it.id })
        }

        private fun saveApp(): App =
            apps.saveAndFlush(
                App(IdGenerator.resourceId(ResourceType.APP), "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z")),
            )

        private fun saveService(
            app: App,
            name: String = "웹",
        ): AppService {
            val service =
                services.saveAndFlush(
                    AppService(IdGenerator.subResourceId(SubResourceType.SERVICE), app, name, AppServiceType.WEB, AppServiceSource.Archive),
                )
            cells.saveAndFlush(AppCell.of(service, app.environments.single()))
            return service
        }

        private fun deploymentOf(
            app: App,
            service: AppService,
            environmentId: String,
            createdAt: Instant = Instant.now(),
        ): Deployment {
            val id = IdGenerator.subResourceId(SubResourceType.DEPLOYMENT)
            return Deployment(
                id,
                app.id,
                service.id,
                environmentId,
                DeploymentTrigger.ARCHIVE,
                "$id.zip",
                USER_ID,
                initialCreatedAt = createdAt,
            )
        }

        private fun consoleDeploymentOf(
            app: App,
            service: AppService,
            environmentId: String,
            commitSha: String,
        ): Deployment =
            Deployment(
                id = IdGenerator.subResourceId(SubResourceType.DEPLOYMENT),
                appId = app.id,
                serviceId = service.id,
                environmentId = environmentId,
                trigger = DeploymentTrigger.CONSOLE,
                archiveKey = null,
                createdBy = USER_ID,
                commitSha = commitSha,
            )

        private companion object {
            const val USER_ID = "user-a1b2c3d4e5f6"
        }
    }
