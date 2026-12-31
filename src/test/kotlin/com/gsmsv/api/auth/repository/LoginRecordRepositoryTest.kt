package com.gsmsv.api.auth.repository

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.auth.service.LoginStateService
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.domain.UserStatus
import com.gsmsv.api.user.repository.UserRepository
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** `DELETE ... RETURNING`으로 한 번만 소모되는지 실제 PostgreSQL로 확인한다 */
@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class LoginRecordRepositoryTest
    @Autowired
    constructor(
        private val repository: LoginRecordRepository,
        private val loginStateService: LoginStateService,
        private val userRepository: UserRepository,
        private val jdbcTemplate: JdbcTemplate,
        private val transactionManager: PlatformTransactionManager,
    ) {
        private val now = Instant.parse("2026-01-01T00:00:00Z")

        @Test
        fun `로그인 state 테이블에 code verifier 컬럼이 있다`() {
            val columnCount =
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = 'auth_login_states' AND column_name = 'code_verifier'",
                    Int::class.java,
                )

            assertEquals(1, columnCount)
        }

        @Test
        fun `계정 연결 state는 요청 사용자와 provider를 보관하고 한 번만 소모한다`() {
            userRepository.saveAndFlush(user("user-0123456789ab"))
            repository.saveState("connection-state", "/", "", "user-0123456789ab", "GITHUB", now, now.plusSeconds(300))

            val state = repository.consumeState("connection-state", now)

            assertEquals("user-0123456789ab", state?.userId)
            assertEquals("GITHUB", state?.connectionProvider)
            assertNull(repository.consumeState("connection-state", now))
        }

        // 트랜잭션 없이 돌아 저장한 사용자가 커밋된다. 같은 DB를 쓰는 다른 테스트에 남지 않게 직접 지운다
        @Test
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        fun `provider가 다르면 오류를 내도 연결 state를 복구하지 않는다`() {
            val userId = "user-155state0001"
            userRepository.saveAndFlush(user(userId))
            try {
                val state = loginStateService.issueConnectionState(userId, "GITHUB") { it }
                val transactionTemplate = TransactionTemplate(transactionManager)

                val error =
                    assertFailsWith<BusinessException> {
                        transactionTemplate.executeWithoutResult {
                            loginStateService.consumeConnectionState(state, "DISCORD")
                        }
                    }
                assertEquals(ErrorCode.OAUTH_STATE_INVALID, error.errorCode)

                val remainingStates =
                    jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM auth_login_states WHERE state_hash = ?",
                        Int::class.java,
                        LoginStateService.sha256(state),
                    )
                assertEquals(0, remainingStates)
            } finally {
                userRepository.deleteById(userId)
            }
        }

        @Test
        fun `state는 한 번만 소모된다`() {
            repository.saveState("hash-1", "/teams", "pkce-verifier", now, now.plusSeconds(300))

            val state = repository.consumeState("hash-1", now)
            assertEquals("/teams", state?.redirect)
            assertEquals("pkce-verifier", state?.codeVerifier)
            assertNull(repository.consumeState("hash-1", now))
        }

        @Test
        fun `만료된 state는 소모되지 않는다`() {
            repository.saveState("hash-2", "/", now, now.plusSeconds(300))

            assertNull(repository.consumeState("hash-2", now.plusSeconds(300)))
        }

        @Test
        fun `임시 코드는 사용자와 redirect를 돌려주고 한 번만 소모된다`() {
            userRepository.saveAndFlush(user("user-0123456789ab"))
            repository.saveCode("code-1", "user-0123456789ab", "/a", now, now.plusSeconds(60))

            val code = repository.consumeCode("code-1", now)

            assertEquals("user-0123456789ab", code?.userId)
            assertEquals("/a", code?.redirect)
            assertNull(repository.consumeCode("code-1", now))
        }

        @Test
        fun `만료된 임시 코드는 소모되지 않는다`() {
            userRepository.saveAndFlush(user("user-0123456789ab"))
            repository.saveCode("code-2", "user-0123456789ab", "/", now, now.plusSeconds(60))

            assertNull(repository.consumeCode("code-2", now.plusSeconds(61)))
        }

        @Test
        fun `만료된 행만 정리한다`() {
            userRepository.saveAndFlush(user("user-0123456789ab"))
            repository.saveState("old-state", "/", now, now.plusSeconds(10))
            repository.saveState("new-state", "/", now, now.plusSeconds(300))
            repository.saveCode("old-code", "user-0123456789ab", "/", now, now.plusSeconds(10))

            val (states, codes) = repository.deleteExpired(now.plusSeconds(60))

            assertEquals(1, states)
            assertEquals(1, codes)
            assertNotNull(repository.consumeState("new-state", now.plusSeconds(60)))
        }

        private fun user(id: String) =
            User(
                id = id,
                dataGsmId = "gsm-$id",
                email = "$id@example.com",
                name = "학생",
                role = Role.USER,
                status = UserStatus.ACTIVE,
                grade = null,
                classNumber = null,
                studentNumber = null,
                createdAt = now,
            )
    }
