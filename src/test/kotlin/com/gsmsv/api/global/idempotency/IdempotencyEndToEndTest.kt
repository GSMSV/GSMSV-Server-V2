package com.gsmsv.api.global.idempotency

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.authorization.Authenticated
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.security.AccessTokenProvider
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.domain.UserStatus
import com.gsmsv.api.user.repository.UserRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

/** 필터·보안·인터셉터·오류 처리를 실제 앱 구성으로 지나 처음 응답을 다시 받는지 확인한다 */
@Import(TestcontainersConfiguration::class, IdempotencyEndToEndTest.TestController::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=${TestTokens.SECRET}"])
@AutoConfigureMockMvc
@Tag("integration")
@Transactional
class IdempotencyEndToEndTest
    @Autowired
    constructor(
        private val mockMvc: MockMvc,
        private val userRepository: UserRepository,
        private val tokenProvider: AccessTokenProvider,
        private val controller: TestController,
    ) {
        @RestController
        class TestController {
            val calls = AtomicInteger()

            @Authenticated
            @Idempotent
            @PostMapping("/test/idempotency")
            @ResponseStatus(HttpStatus.CREATED)
            fun create(
                @RequestBody body: Map<String, Any?>,
            ): Map<String, Any?> = mapOf("call" to calls.incrementAndGet(), "name" to body["name"])

            @Authenticated
            @Idempotent
            @PostMapping("/test/idempotency/fail")
            fun fail(
                @RequestBody body: Map<String, Any?>,
            ): Map<String, Any?> {
                calls.incrementAndGet()
                throw BusinessException(ErrorCode.CONFLICT)
            }
        }

        private val userId = "user-0123456789ab"
        private lateinit var token: String

        @BeforeEach
        fun setUp() {
            controller.calls.set(0)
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
                    createdAt = Instant.parse("2026-01-01T00:00:00Z"),
                ),
            )
            token = TestTokens(tokenProvider).user(userId)
        }

        private fun send(
            path: String = "/test/idempotency",
            body: String = """{"name":"앱"}""",
            key: String? = "key-1",
        ) = mockMvc.post(path) {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = body
            key?.let { header(IdempotencyInterceptor.HEADER, it) }
        }

        @Test
        fun `같은 키로 다시 보내면 처리하지 않고 처음 응답을 그대로 돌려준다`() {
            val first =
                send()
                    .andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString

            val second =
                send()
                    .andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString

            assertEquals(first, second)
            assertEquals(1, controller.calls.get())
        }

        @Test
        fun `같은 키에 본문이 다르면 422 IDEMPOTENCY_KEY_REUSED다`() {
            send()

            send(body = """{"name":"다른 앱"}""").andExpect {
                status { isUnprocessableContent() }
                jsonPath("$.code") { value("IDEMPOTENCY_KEY_REUSED") }
            }
            assertEquals(1, controller.calls.get())
        }

        @Test
        fun `키가 없으면 매번 처리한다`() {
            send(key = null)
            send(key = null)

            assertEquals(2, controller.calls.get())
        }

        @Test
        fun `오류 응답은 저장하지 않아 같은 키로 다시 시도할 수 있다`() {
            send(path = "/test/idempotency/fail").andExpect { status { isConflict() } }
            send(path = "/test/idempotency/fail").andExpect { status { isConflict() } }

            assertEquals(2, controller.calls.get())
        }

        @Test
        fun `키 형식이 틀리면 400 INVALID_REQUEST다`() {
            send(key = "a".repeat(65)).andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_REQUEST") }
            }
            assertEquals(0, controller.calls.get())
        }
    }
