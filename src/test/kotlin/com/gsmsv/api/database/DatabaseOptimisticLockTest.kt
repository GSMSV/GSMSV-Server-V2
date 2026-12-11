package com.gsmsv.api.database

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.repository.UserRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.orm.ObjectOptimisticLockingFailureException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 로더가 돌려준 분리된 [Database]를 service가 저장할 때 다른 요청의 변경을 덮어쓰지 않는지 본다.
 * 요청마다 트랜잭션이 따로라는 점을 재현해야 해서 테스트 전체를 한 트랜잭션으로 묶지 않는다.
 */
@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
class DatabaseOptimisticLockTest
    @Autowired
    constructor(
        private val databaseRepository: DatabaseRepository,
        private val userRepository: UserRepository,
    ) {
        private val databaseIds = mutableListOf<String>()
        private val userIds = mutableListOf<String>()

        @AfterEach
        fun cleanUp() {
            databaseRepository.deleteAllById(databaseIds)
            userRepository.deleteAllById(userIds)
        }

        @Test
        fun `새 DB는 version 0으로 저장된다`() {
            val saved = saveDatabase()

            assertEquals(0L, databaseRepository.findById(saved.id).orElseThrow().version)
        }

        @Test
        fun `같은 DB를 먼저 저장한 요청이 있으면 늦게 저장하는 요청은 실패하고 앞의 변경이 남는다`() {
            val id = saveDatabase().id
            val first = databaseRepository.findById(id).orElseThrow()
            val second = databaseRepository.findById(id).orElseThrow()

            first.rename("먼저 바꾼 이름")
            databaseRepository.saveAndFlush(first)
            second.rename("늦게 바꾼 이름")

            assertFailsWith<ObjectOptimisticLockingFailureException> { databaseRepository.saveAndFlush(second) }
            val stored = databaseRepository.findById(id).orElseThrow()
            assertEquals("먼저 바꾼 이름", stored.name)
            assertEquals(1L, stored.version)
        }

        private fun saveDatabase(): Database {
            val userId = IdGenerator.userId()
            userRepository.saveAndFlush(
                User(id = userId, dataGsmId = "gsm-$userId", email = "$userId@example.com", name = "테스트 사용자"),
            )
            userIds += userId
            val database =
                Database
                    .create(
                        id = IdGenerator.resourceId(ResourceType.DATABASE),
                        name = "잠금 테스트 DB",
                        owner = Owner.User(userId),
                        engine = DatabaseEngine.MYSQL,
                        createdBy = userId,
                        expiresAt = Instant.now().plusSeconds(14 * 24 * 3600),
                    ).apply { markActive() }
            databaseIds += database.id
            return databaseRepository.saveAndFlush(database)
        }
    }
