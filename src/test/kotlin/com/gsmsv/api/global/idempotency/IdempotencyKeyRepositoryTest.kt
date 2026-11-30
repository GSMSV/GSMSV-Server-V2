package com.gsmsv.api.global.idempotency

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.domain.UserStatus
import com.gsmsv.api.user.repository.UserRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `INSERT ... ON CONFLICT` 점유와 만료가 실제 PostgreSQL에서 맞게 동작하는지 확인한다 */
@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class IdempotencyKeyRepositoryTest
    @Autowired
    constructor(
        private val repository: IdempotencyKeyRepository,
        private val userRepository: UserRepository,
    ) {
        private val now = Instant.parse("2026-01-01T00:00:00Z")
        private val userId = "user-0123456789ab"
        private val response = StoredResponse(201, "application/json", "/api/v2/apps/x", """{"id":"app-1"}""".toByteArray())

        @BeforeEach
        fun saveUser() {
            userRepository.saveAndFlush(
                User(
                    id = userId,
                    dataGsmId = "school-1",
                    email = "student@example.com",
                    name = "학생",
                    role = Role.USER,
                    status = UserStatus.ACTIVE,
                    grade = null,
                    classNumber = null,
                    studentNumber = null,
                    createdAt = now,
                ),
            )
        }

        private fun claim(
            token: String,
            at: Instant = now,
            hash: String = "hash",
        ) = repository.tryClaim(userId, "key", hash, token, at, at.plusSeconds(300))

        @Test
        fun `만료되지 않은 키는 한 번만 점유한다`() {
            assertTrue(claim("t1"))
            assertFalse(claim("t2"))

            val record = assertNotNull(repository.find(userId, "key", now))
            assertEquals("hash", record.requestHash)
            assertNull(record.response)
        }

        @Test
        fun `저장한 응답을 그대로 꺼낸다`() {
            claim("t1")
            assertTrue(repository.complete(userId, "key", "t1", "hash", response, now, now.plusSeconds(86_400)))

            val stored = assertNotNull(repository.find(userId, "key", now.plusSeconds(3_600))?.response)
            assertEquals(201, stored.status)
            assertEquals("application/json", stored.contentType)
            assertEquals("/api/v2/apps/x", stored.location)
            assertEquals("""{"id":"app-1"}""", String(stored.body))
        }

        @Test
        fun `점유 시간이 지난 처리 중 키는 다른 요청이 가져가고 앞 요청은 덮어쓰지 못한다`() {
            claim("t1")

            assertTrue(claim("t2", at = now.plusSeconds(300), hash = "other"))
            assertFalse(repository.complete(userId, "key", "t1", "hash", response, now, now.plusSeconds(86_400)))
            repository.release(userId, "key", "t1")
            assertEquals("other", repository.find(userId, "key", now.plusSeconds(300))?.requestHash)
        }

        @Test
        fun `점유 시간이 지나 정리된 키도 처리가 끝나면 응답을 저장한다`() {
            claim("t1")
            repository.deleteExpired(now.plusSeconds(300))

            assertTrue(repository.complete(userId, "key", "t1", "hash", response, now.plusSeconds(400), now.plusSeconds(86_400)))
            assertNotNull(repository.find(userId, "key", now.plusSeconds(400))?.response)
        }

        @Test
        fun `점유를 풀면 같은 키로 다시 점유할 수 있다`() {
            claim("t1")
            repository.release(userId, "key", "t1")

            assertNull(repository.find(userId, "key", now))
            assertTrue(claim("t2"))
        }

        @Test
        fun `응답을 저장한 키는 풀리지 않는다`() {
            claim("t1")
            repository.complete(userId, "key", "t1", "hash", response, now, now.plusSeconds(86_400))
            repository.release(userId, "key", "t1")

            assertNotNull(repository.find(userId, "key", now)?.response)
        }

        @Test
        fun `만료된 키는 찾지 않고 정리한다`() {
            claim("t1")
            repository.complete(userId, "key", "t1", "hash", response, now, now.plusSeconds(86_400))

            assertNull(repository.find(userId, "key", now.plusSeconds(86_400)))
            assertEquals(1, repository.deleteExpired(now.plusSeconds(86_400)))
        }

        @Test
        fun `키는 사용자마다 따로 센다`() {
            userRepository.saveAndFlush(
                User(
                    id = "user-ba9876543210",
                    dataGsmId = "school-2",
                    email = "other@example.com",
                    name = "다른 학생",
                    role = Role.USER,
                    status = UserStatus.ACTIVE,
                    grade = null,
                    classNumber = null,
                    studentNumber = null,
                    createdAt = now,
                ),
            )
            claim("t1")

            assertTrue(repository.tryClaim("user-ba9876543210", "key", "hash", "t2", now, now.plusSeconds(300)))
        }
    }
