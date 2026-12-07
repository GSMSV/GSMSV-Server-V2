package com.gsmsv.api.app.service

import com.gsmsv.api.app.config.AppVariableProperties
import com.gsmsv.api.app.crypto.AppVariableCipher
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.AppVariable
import com.gsmsv.api.app.domain.AppVariableId
import com.gsmsv.api.app.dto.PutVariableRequest
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppVariableRepository
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppVariableServiceTest {
    private val cellQueryService = mockk<AppCellQueryService>()
    private val cellRepository = mockk<AppCellRepository>()
    private val variableRepository = mockk<AppVariableRepository>(relaxed = true)
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val cipher = AppVariableCipher(Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }))
    private val properties = AppVariableProperties(reservedNames = setOf("PORT"), maxCellBytes = 64)
    private val now = Instant.parse("2026-12-07T00:00:00Z")
    private val service =
        AppVariableService(
            cellQueryService,
            cellRepository,
            variableRepository,
            properties,
            auditRecorder,
            cipher,
            Clock.fixed(now, ZoneOffset.UTC),
        )

    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val production = app.environments.single()
    private val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
    private val cell = AppCell.of(web, production)

    init {
        every { cellQueryService.loadEnvironment(app, production.id) } returns production
        every { cellRepository.findForUpdate(AppCellId(SERVICE_ID, production.id)) } returns cell
        every { variableRepository.sumSizeBytesExcept(any(), any(), any()) } returns 0
        every { variableRepository.findById(any()) } returns Optional.empty()
        every { variableRepository.save(any()) } answers { firstArg() }
    }

    @Test
    fun `일반 변수를 넣으면 값을 돌려주고 칸 재시작을 요청한다`() {
        val saved = slot<AppVariable>()
        every { variableRepository.save(capture(saved)) } answers { firstArg() }

        val response = put("DB_USER", PutVariableRequest("postgres", secret = false))

        assertEquals("postgres", response.value)
        assertFalse(response.secret)
        assertTrue(response.restarting)
        assertEquals("postgres", saved.captured.value)
        assertEquals(now, cell.restartRequestedAt)
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `비밀 변수는 평문 없이 암호문만 저장하고 응답 값은 null이다`() {
        val saved = slot<AppVariable>()
        every { variableRepository.save(capture(saved)) } answers { firstArg() }

        val response = put("API_KEY", PutVariableRequest("평문-비밀", secret = true))

        assertNull(response.value)
        assertTrue(response.secret)
        assertNull(saved.captured.value)
        val encrypted = saved.captured.encryptedValue!!
        assertFalse(encrypted.contains("평문-비밀"))
        assertEquals("평문-비밀", cipher.decrypt(saved.captured.id, encrypted))
        assertEquals("API_KEY".length + "평문-비밀".toByteArray().size, saved.captured.sizeBytes)
    }

    @Test
    fun `비밀 변수 변경은 값 없이 이름과 동작만 감사 로그에 남긴다`() {
        put("API_KEY", PutVariableRequest("평문-비밀", secret = true))

        verify {
            auditRecorder.record(
                UserActor(USER_ID),
                AuditEventType.APP_CELL_SECRET_VARIABLE_CHANGE,
                "grn:$USER_ID:$APP_ID/$SERVICE_ID",
                mapOf("environment_id" to production.id, "name" to "API_KEY", "action" to "created"),
            )
        }
    }

    @Test
    fun `비밀 변수를 일반 변수로 바꿔도 감사 로그에 남긴다`() {
        val id = AppVariableId.of(cell.id, "API_KEY")
        val existing = AppVariable.secret(id, cipher.encrypt(id, "old"), "old")
        every { variableRepository.findById(id) } returns Optional.of(existing)

        put("API_KEY", PutVariableRequest("new", secret = false))

        assertFalse(existing.secret)
        assertNull(existing.encryptedValue)
        assertEquals("new", existing.value)
        verify {
            auditRecorder.record(
                any(),
                AuditEventType.APP_CELL_SECRET_VARIABLE_CHANGE,
                any(),
                mapOf("environment_id" to production.id, "name" to "API_KEY", "action" to "updated"),
            )
        }
    }

    @Test
    fun `예약 이름은 400 RESERVED_NAME이다`() {
        val exception = assertThrows<BusinessException> { put("PORT", PutVariableRequest("8080", secret = false)) }

        assertEquals(ErrorCode.RESERVED_NAME, exception.errorCode)
        verify(exactly = 0) { variableRepository.save(any()) }
    }

    @Test
    fun `이름 형식이 틀리면 400 VALIDATION_FAILED다`() {
        listOf("db_user", "1ST", "A-B", "", "A".repeat(256)).forEach { name ->
            val exception = assertThrows<BusinessException> { put(name, PutVariableRequest("x", secret = false)) }
            assertEquals(ErrorCode.VALIDATION_FAILED, exception.errorCode)
        }
    }

    @Test
    fun `칸 합계가 한도를 넘으면 413 PAYLOAD_TOO_LARGE이고 저장하지 않는다`() {
        every { variableRepository.sumSizeBytesExcept(SERVICE_ID, production.id, "BIG") } returns 60

        val exception = assertThrows<BusinessException> { put("BIG", PutVariableRequest("12", secret = false)) }

        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, exception.errorCode)
        assertEquals(64, exception.details?.get("limit"))
        assertEquals(65L, (exception.details?.get("used") as Number).toLong())
        verify(exactly = 0) { variableRepository.save(any()) }
        assertNull(cell.restartRequestedAt)
    }

    @Test
    fun `칸 합계가 한도와 같으면 저장한다`() {
        every { variableRepository.sumSizeBytesExcept(SERVICE_ID, production.id, "BIG") } returns 60

        val response = put("BIG", PutVariableRequest("1", secret = false))

        assertEquals("1", response.value)
    }

    @Test
    fun `암호화 키가 없으면 비밀 변수 저장은 503이다`() {
        val noCipher =
            AppVariableService(cellQueryService, cellRepository, variableRepository, properties, auditRecorder, null)

        val exception =
            assertThrows<BusinessException> {
                noCipher.put(UserActor(USER_ID), app, web, production.id, "API_KEY", PutVariableRequest("s", secret = true))
            }

        assertEquals(ErrorCode.APP_SECRET_VARIABLE_NOT_CONFIGURED, exception.errorCode)
    }

    @Test
    fun `변수를 지우면 칸 재시작을 요청한다`() {
        val id = AppVariableId.of(cell.id, "DB_USER")
        val existing = AppVariable.plain(id, "postgres")
        every { variableRepository.findById(id) } returns Optional.of(existing)

        service.delete(UserActor(USER_ID), app, web, production.id, "DB_USER")

        verify { variableRepository.delete(existing) }
        assertEquals(now, cell.restartRequestedAt)
        verify(exactly = 0) { auditRecorder.record(any(), any(), any(), any()) }
    }

    @Test
    fun `비밀 변수를 지우면 감사 로그에 남긴다`() {
        val id = AppVariableId.of(cell.id, "API_KEY")
        every { variableRepository.findById(id) } returns Optional.of(AppVariable.secret(id, cipher.encrypt(id, "s"), "s"))

        service.delete(UserActor(USER_ID), app, web, production.id, "API_KEY")

        verify {
            auditRecorder.record(
                any(),
                AuditEventType.APP_CELL_SECRET_VARIABLE_CHANGE,
                any(),
                mapOf("environment_id" to production.id, "name" to "API_KEY", "action" to "deleted"),
            )
        }
    }

    @Test
    fun `없는 변수를 지우면 404다`() {
        val exception = assertThrows<BusinessException> { service.delete(UserActor(USER_ID), app, web, production.id, "NOPE") }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, exception.errorCode)
        assertNull(cell.restartRequestedAt)
    }

    @Test
    fun `예약 이름이어도 이미 있는 변수는 지울 수 있다`() {
        val id = AppVariableId.of(cell.id, "PORT")
        every { variableRepository.findById(id) } returns Optional.of(AppVariable.plain(id, "8080"))

        service.delete(UserActor(USER_ID), app, web, production.id, "PORT")

        verify { variableRepository.delete(any()) }
    }

    @Test
    fun `빌드에는 일반 변수만 넘긴다`() {
        every { variableRepository.findAllByCell(SERVICE_ID, production.id) } returns
            listOf(
                AppVariable.secret(AppVariableId.of(cell.id, "API_KEY"), "암호문", "비밀"),
                AppVariable.plain(AppVariableId.of(cell.id, "DB_USER"), "postgres"),
            )

        assertEquals(mapOf("DB_USER" to "postgres"), service.buildVariables(cell.id))
    }

    @Test
    fun `요청과 엔티티를 문자열로 바꿔도 값이 나오지 않는다`() {
        val id = AppVariableId.of(cell.id, "API_KEY")

        assertFalse(PutVariableRequest("평문-비밀", secret = true).toString().contains("평문-비밀"))
        assertFalse(AppVariable.plain(id, "평문-비밀").toString().contains("평문-비밀"))
    }

    private fun put(
        name: String,
        request: PutVariableRequest,
    ) = service.put(UserActor(USER_ID), app, web, production.id, name, request)

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val SERVICE_ID = "service-6b1n5m9k"
    }
}
