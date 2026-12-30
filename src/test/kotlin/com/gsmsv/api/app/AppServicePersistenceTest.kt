package com.gsmsv.api.app

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.app.service.SubdomainAvailabilityService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.grn.SubResourceType
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class AppServicePersistenceTest
    @Autowired
    constructor(
        private val apps: AppRepository,
        private val environments: AppEnvironmentRepository,
        private val services: AppServiceRepository,
        private val cells: AppCellRepository,
        private val serviceReader: AppServiceResourceReader,
        private val appReader: AppResourceReader,
        private val loader: SubResourceLoader,
        private val availability: SubdomainAvailabilityService,
        private val entityManager: EntityManager,
    ) {
        @Test
        fun `GitHub 연결과 환경별 칸을 저장하고 서브도메인 점유를 조회한다`() {
            val app = saveApp()
            val source = AppServiceSource.Github("ghc-5r8t2y6w3kqm", "example/repo", "backend", listOf("backend/**"))
            val service =
                services.saveAndFlush(
                    AppService(
                        IdGenerator.subResourceId(SubResourceType.SERVICE),
                        app,
                        "웹",
                        AppServiceType.WEB,
                        source,
                        initialIsPublic = true,
                    ),
                )
            cells.saveAndFlush(AppCell.of(service, app.environments.single(), "hello-app"))
            entityManager.clear()

            val loaded = serviceReader.findById(service.id) ?: error("서비스를 찾을 수 없습니다.")
            assertEquals(source, loaded.source)
            assertEquals(app.id, loaded.parentId)
            assertEquals(1, services.findAllByAppId(app.id).size)
            assertEquals(1, cells.findAllByServiceId(service.id).size)
            assertEquals("taken", availability.check("hello-app").reason)
            assertTrue(availability.check("free-app").available)
        }

        @Test
        fun `다른 앱의 서비스 id는 부모 앱 로더로 조회할 수 없다`() {
            val first = saveApp()
            val second = saveApp()
            val service = saveWeb(second, "second-app")

            // @SpringBootTest가 깔아 둔 가짜 요청에는 @RequirePermission 선언이 없어 로더가 거절한다. 요청 밖 호출로 부른다
            val requestAttributes = RequestContextHolder.getRequestAttributes()
            RequestContextHolder.resetRequestAttributes()
            val error =
                try {
                    assertThrows<BusinessException> {
                        loader.load(
                            UserActor(USER_ID),
                            GrnParser.format(first.owner.id, first.id),
                            service.id,
                            Action.VIEW,
                            appReader,
                            serviceReader,
                        )
                    }
                } finally {
                    RequestContextHolder.setRequestAttributes(requestAttributes)
                }

            assertEquals(ErrorCode.RESOURCE_NOT_FOUND, error.errorCode)
        }

        @Test
        fun `production 서브도메인은 다른 앱에서도 중복 저장할 수 없다`() {
            saveWeb(saveApp(), "shared-app")
            val second = saveApp()

            assertThrows<DataIntegrityViolationException> { saveWeb(second, "shared-app") }
        }

        @Test
        fun `앱 삭제가 끝나면 칸과 서비스가 지워지고 서브도메인을 다시 쓸 수 있다`() {
            val app = saveApp()
            val service = saveWeb(app, "released-app")
            val environmentId = app.environments.single().id
            // 운영의 삭제 마무리는 새 트랜잭션에서 앱을 다시 읽는다. 일괄 삭제는 영속성 컨텍스트에 남은 환경을 지우지 않으므로 같은 상태로 맞춘다
            entityManager.flush()
            entityManager.clear()
            val stored = apps.findById(app.id).orElseThrow()

            environments.deleteAllByAppId(stored.id)
            apps.delete(stored)
            entityManager.flush()
            entityManager.clear()

            assertFalse(cells.existsByName("released-app"))
            assertFalse(services.existsById(service.id))
            assertFalse(apps.existsById(app.id))
            assertEquals(0, cells.findAllByEnvironmentId(environmentId).size)
        }

        private fun saveApp(): App =
            apps.saveAndFlush(
                App(IdGenerator.resourceId(ResourceType.APP), "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z")),
            )

        private fun saveWeb(
            app: App,
            subdomain: String,
        ): AppService {
            val service =
                services.saveAndFlush(
                    AppService(
                        IdGenerator.subResourceId(SubResourceType.SERVICE),
                        app,
                        "웹",
                        AppServiceType.WEB,
                        AppServiceSource.Archive,
                        initialIsPublic = true,
                    ),
                )
            cells.saveAndFlush(AppCell.of(service, app.environments.single(), subdomain))
            return service
        }

        private companion object {
            const val USER_ID = "user-a1b2c3d4e5f6"
        }
    }
