package com.gsmsv.api.database

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStorageLevel
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.database.repository.DatabaseStorageUsageRepository
import com.gsmsv.api.database.service.DatabaseResourceReader
import com.gsmsv.api.database.service.DatabaseUsageReader
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.repository.UserRepository
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class DatabasePersistenceTest
    @Autowired
    constructor(
        private val databaseRepository: DatabaseRepository,
        private val databaseReader: DatabaseResourceReader,
        private val userRepository: UserRepository,
        private val usageRepository: DatabaseStorageUsageRepository,
        private val usageReader: DatabaseUsageReader,
    ) {
        @Test
        fun `저장한 DB를 id로 다시 꺼내고 소유자를 그대로 돌려준다`() {
            val creatorId = saveUser()
            val database = saveDatabase(Owner.User(creatorId), creatorId)

            val found = databaseReader.findById(database.id)

            assertNotNull(found)
            assertEquals(Owner.User(creatorId), found.owner)
            assertEquals(ResourceType.DATABASE, databaseReader.type)
        }

        @Test
        fun `삭제 표시가 된 DB는 조회와 목록에서 빠진다`() {
            val creatorId = saveUser()
            val database = saveDatabase(Owner.User(creatorId), creatorId)
            database.markActive()
            database.startDeleting()
            database.markDeleted()
            databaseRepository.saveAndFlush(database)

            assertNull(databaseReader.findById(database.id))
            assertTrue(databaseReader.findAllByOwners(listOf(Owner.User(creatorId))).isEmpty())
            // 행은 지워지지 않고 남아 있다
            assertNotNull(databaseRepository.findById(database.id).orElse(null))
        }

        @Test
        fun `소유자 목록으로 개인 DB와 팀 DB를 함께 거른다`() {
            val creatorId = saveUser()
            val teamId = IdGenerator.teamId()
            val mine = saveDatabase(Owner.User(creatorId), creatorId)
            val teams = saveDatabase(Owner.Team(teamId), creatorId)
            saveDatabase(Owner.Team(IdGenerator.teamId()), creatorId)

            val ids = databaseReader.findAllByOwners(listOf(Owner.User(creatorId), Owner.Team(teamId))).map { it.id }

            assertEquals(setOf(mine.id, teams.id), ids.toSet())
        }

        @Test
        fun `소유자 용량은 삭제되지 않은 DB의 마지막 측정값을 더하고 측정 전이면 시각이 null이다`() {
            val creatorId = saveUser()
            val owner = Owner.User(creatorId)
            val first = saveDatabase(owner, creatorId)
            val second = saveDatabase(owner, creatorId)
            assertEquals(0.0, usageReader.ownerUsedGib(owner))
            assertNull(usageReader.ownerUsageUpdatedAt(owner))

            val measuredAt = Instant.parse("2026-12-31T00:00:00Z")
            usageRepository.saveAll(mapOf(first.id to 1L, second.id to 1L), measuredAt.minusSeconds(600))
            usageRepository.saveAll(mapOf(first.id to (1L shl 30), second.id to (1L shl 29)), measuredAt)

            assertEquals(0.5, usageReader.usedGib(second.id))
            assertEquals(1.5, usageReader.ownerUsedGib(owner))
            assertEquals(measuredAt, usageReader.ownerUsageUpdatedAt(owner))

            first.markActive()
            first.startDeleting()
            first.markDeleted()
            databaseRepository.saveAndFlush(first)
            assertEquals(0.5, usageReader.ownerUsedGib(owner))
        }

        @Test
        fun `용량 단계는 소유자마다 하나만 남기고 없으면 NORMAL이다`() {
            val owner = Owner.Team(IdGenerator.teamId())
            assertEquals(DatabaseStorageLevel.NORMAL, usageRepository.findLevel(owner))

            usageRepository.saveLevel(owner, DatabaseStorageLevel.WARNING)
            usageRepository.saveLevel(owner, DatabaseStorageLevel.FULL)

            assertEquals(DatabaseStorageLevel.FULL, usageRepository.findLevel(owner))
        }

        private fun saveUser(): String {
            val id = IdGenerator.userId()
            userRepository.saveAndFlush(
                User(id = id, dataGsmId = "gsm-$id", email = "$id@example.com", name = "테스트 사용자"),
            )
            return id
        }

        private fun saveDatabase(
            owner: Owner,
            createdBy: String,
        ): Database =
            databaseRepository.saveAndFlush(
                Database.create(
                    id = IdGenerator.resourceId(ResourceType.DATABASE),
                    name = "통합 테스트 DB",
                    owner = owner,
                    engine = DatabaseEngine.MYSQL,
                    createdBy = createdBy,
                    expiresAt = Instant.now().plusSeconds(14 * 24 * 3600),
                ),
            )
    }
