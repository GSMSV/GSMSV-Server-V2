package com.gsmsv.api.app

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.AppVariable
import com.gsmsv.api.app.domain.AppVariableId
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.app.repository.AppVariableRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.grn.SubResourceType
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class AppVariablePersistenceTest
    @Autowired
    constructor(
        private val apps: AppRepository,
        private val services: AppServiceRepository,
        private val cells: AppCellRepository,
        private val variables: AppVariableRepository,
        private val entityManager: EntityManager,
    ) {
        @Test
        fun `칸 변수를 이름순으로 읽고 합계 크기는 바꿀 변수를 빼고 센다`() {
            val cellId = saveCell()
            variables.saveAndFlush(AppVariable.plain(AppVariableId.of(cellId, "B_VAR"), "bb"))
            variables.saveAndFlush(AppVariable.secret(AppVariableId.of(cellId, "A_KEY"), "암호문", "비밀"))
            entityManager.clear()

            val loaded = variables.findAllByCell(cellId.serviceId, cellId.environmentId)
            assertEquals(listOf("A_KEY", "B_VAR"), loaded.map { it.name })
            assertNull(loaded.first().value)
            assertEquals("B_VAR".length + 2L, variables.sumSizeBytesExcept(cellId.serviceId, cellId.environmentId, "A_KEY"))
        }

        @Test
        fun `칸의 서비스가 지워지면 변수도 함께 지운다`() {
            val cellId = saveCell()
            val id = AppVariableId.of(cellId, "DB_USER")
            variables.saveAndFlush(AppVariable.plain(id, "postgres"))
            entityManager.clear()

            services.delete(services.findById(cellId.serviceId).orElseThrow())
            services.flush()
            entityManager.clear()

            assertFalse(variables.existsById(id))
        }

        @Test
        fun `재시작 요청 시각을 칸에 남긴다`() {
            val cellId = saveCell()
            val at = Instant.parse("2026-12-07T00:00:00Z")
            cells.findForUpdate(cellId)!!.requestRestart(at)
            cells.flush()
            entityManager.clear()

            assertEquals(at, cells.findById(cellId).orElseThrow().restartRequestedAt)
        }

        private fun saveCell(): AppCellId {
            val app =
                apps.saveAndFlush(
                    App(IdGenerator.resourceId(ResourceType.APP), "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z")),
                )
            val service =
                services.saveAndFlush(
                    AppService(IdGenerator.subResourceId(SubResourceType.SERVICE), app, "웹", AppServiceType.WEB, AppServiceSource.Archive),
                )
            return cells.saveAndFlush(AppCell.of(service, app.environments.single())).id
        }

        private companion object {
            const val USER_ID = "user-a1b2c3d4e5f6"
        }
    }
