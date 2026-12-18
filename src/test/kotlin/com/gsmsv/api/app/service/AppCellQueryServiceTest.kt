package com.gsmsv.api.app.service

import com.gsmsv.api.app.config.AppSubdomainProperties
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.AppVariable
import com.gsmsv.api.app.domain.AppVariableId
import com.gsmsv.api.app.dto.VariableResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppVariableRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppCellQueryServiceTest {
    private val environmentRepository = mockk<AppEnvironmentRepository>()
    private val cellRepository = mockk<AppCellRepository>()
    private val variableRepository = mockk<AppVariableRepository>()
    private val permissionsResolver = mockk<PermissionsResolver>()
    private val subdomainProperties = AppSubdomainProperties(baseDomain = "example.com")
    private val query =
        AppCellQueryService(environmentRepository, cellRepository, variableRepository, permissionsResolver, subdomainProperties)
    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val production = app.environments.single()

    init {
        every { environmentRepository.findById(production.id) } returns Optional.of(production)
        every { permissionsResolver.resolve(any(), any<App>(), any()) } returns mapOf("view" to true, "update" to true)
        every { variableRepository.findAllByCell(any(), any()) } returns emptyList()
    }

    @Test
    fun `변수 목록에서 비밀 변수의 값은 null로 가린다`() {
        val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
        val cell = AppCell.of(web, production)
        every { cellRepository.findById(cell.id) } returns Optional.of(cell)
        every { variableRepository.findAllByCell(SERVICE_ID, production.id) } returns
            listOf(
                AppVariable.secret(AppVariableId.of(cell.id, "API_KEY"), "암호문", "평문-비밀"),
                AppVariable.plain(AppVariableId.of(cell.id, "DB_USER"), "postgres"),
            )

        val detail = query.get(UserActor(USER_ID), app, web, production.id)

        assertEquals(
            listOf(VariableResponse("API_KEY", true, null), VariableResponse("DB_USER", false, "postgres")),
            detail.variables,
        )
    }

    @Test
    fun `공개 web의 production 칸은 서브도메인으로 주소를 만든다`() {
        val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive, initialIsPublic = true)
        val cell = AppCell.of(web, production, "welcome-api")
        every { cellRepository.findById(cell.id) } returns Optional.of(cell)

        val detail = query.get(UserActor(USER_ID), app, web, production.id)

        assertEquals("https://welcome-api.example.com", detail.url)
        assertEquals("welcome-api", detail.subdomain)
    }

    @Test
    fun `비공개 서비스나 worker는 주소가 없다`() {
        val worker = AppService(SERVICE_ID, app, "워커", AppServiceType.WORKER, AppServiceSource.Archive)
        val cell = AppCell.of(worker, production)
        every { cellRepository.findById(cell.id) } returns Optional.of(cell)

        val detail = query.get(UserActor(USER_ID), app, worker, production.id)

        assertNull(detail.url)
    }

    @Test
    fun `비production 공개 web은 서비스·환경 id로 자동 주소를 만든다`() {
        val staging = AppEnvironment("env-8qz3m8k2", app, "staging")
        every { environmentRepository.findById(staging.id) } returns Optional.of(staging)
        val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive, initialIsPublic = true)
        val cell = AppCell.of(web, staging)
        every { cellRepository.findById(cell.id) } returns Optional.of(cell)

        val detail = query.get(UserActor(USER_ID), app, web, staging.id)

        assertEquals("https://6b1n5m9k--8qz3m8k2.example.com", detail.url)
    }

    @Test
    fun `연결한 DB가 있으면 앱 소유자로 GRN을 만든다`() {
        val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
        val cell = AppCell.of(web, production).apply { connectDatabase("db-k3m9x2p7q4ta") }
        every { cellRepository.findById(cell.id) } returns Optional.of(cell)

        val detail = query.get(UserActor(USER_ID), app, web, production.id)

        assertEquals("grn:$USER_ID:db-k3m9x2p7q4ta", detail.database?.grn)
    }

    @Test
    fun `다른 앱의 환경 id는 404다`() {
        val otherApp = App("app-7qz3m8k2x5ra", "다른 앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)

        val error = assertThrows<BusinessException> { query.get(UserActor(USER_ID), otherApp, web, production.id) }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `환경 id 형식이 틀리면 400이다`() {
        val web = AppService(SERVICE_ID, app, "웹", AppServiceType.WEB, AppServiceSource.Archive)

        val error = assertThrows<BusinessException> { query.get(UserActor(USER_ID), app, web, "env-short") }

        assertEquals(ErrorCode.INVALID_RESOURCE_ID, error.errorCode)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val SERVICE_ID = "service-6b1n5m9k"
    }
}
