package com.gsmsv.api.user.repository

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.domain.UserStatus
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class UserConnectionRepositoryTest
    @Autowired
    constructor(
        private val userConnectionRepository: UserConnectionRepository,
        private val userRepository: UserRepository,
    ) {
        @Test
        fun `연결은 사용자별 provider와 외부 계정별 provider에 한 건만 저장한다`() {
            userRepository.saveAllAndFlush(listOf(user(USER_ID), user(OTHER_USER_ID)))

            assertEquals(1, insert(USER_ID, "GITHUB", "external-1"))
            assertEquals(1, insert(USER_ID, "DISCORD", "external-1"))
            assertEquals(0, insert(OTHER_USER_ID, "GITHUB", "external-1"))
            assertEquals(0, insert(USER_ID, "GITHUB", "external-2"))
            assertTrue(userConnectionRepository.existsByUserIdAndProvider(USER_ID, ConnectionProvider.GITHUB))
            assertFalse(userConnectionRepository.existsByUserIdAndProvider(OTHER_USER_ID, ConnectionProvider.GITHUB))
        }

        private fun insert(
            userId: String,
            provider: String,
            externalId: String,
        ): Int = userConnectionRepository.insertIfAbsent(userId, provider, externalId, "표시 이름", Instant.parse("2026-01-01T00:00:00Z"))

        private fun user(id: String) =
            User(
                id = id,
                dataGsmId = "school-$id",
                email = "$id@example.com",
                name = "학생",
                role = Role.USER,
                status = UserStatus.ACTIVE,
            )

        private companion object {
            const val USER_ID = "user-0123456789ab"
            const val OTHER_USER_ID = "user-b123456789ab"
        }
    }
