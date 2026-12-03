package com.gsmsv.api.app.service

import com.gsmsv.api.app.crypto.AppRegistryAuthCipher
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.dto.CreateServiceRequest
import com.gsmsv.api.app.dto.CreateServiceSourceRequest
import com.gsmsv.api.app.dto.RegistryAuthRequest
import com.gsmsv.api.app.dto.SubdomainAvailabilityResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppQuotaLock
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.github.client.GithubRepositoryInfo
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.service.TeamService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.Base64
import java.util.Optional
import kotlin.test.assertEquals

class AppServiceCommandServiceTest {
    private val appRepository = mockk<AppRepository>()
    private val memberships = mockk<TeamMembershipReader>()
    private val loader = ServiceResourceLoader(AuthorizationPolicy(memberships), mockk<AuthorizationAuditLogger>(relaxed = true))
    private val appReader = AppResourceReader(appRepository)
    private val teamService = mockk<TeamService>()
    private val quotaLock = mockk<AppQuotaLock>(relaxed = true)
    private val quotaService = mockk<AppQuotaService>()
    private val serviceRepository = mockk<AppServiceRepository>()
    private val cellRepository = mockk<AppCellRepository>()
    private val githubConnectionQueryService = mockk<GithubConnectionQueryService>()
    private val subdomainAvailabilityService = mockk<SubdomainAvailabilityService>()
    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))

    private fun service(cipher: AppRegistryAuthCipher? = null) =
        AppServiceCommandService(
            loader,
            appReader,
            teamService,
            quotaLock,
            quotaService,
            serviceRepository,
            cellRepository,
            githubConnectionQueryService,
            subdomainAvailabilityService,
            cipher,
        )

    init {
        every { appRepository.findById(APP_ID) } returns Optional.of(app)
        every { serviceRepository.countByAppId(APP_ID) } returns 0
        every { serviceRepository.existsByAppIdAndName(APP_ID, any()) } returns false
        every { serviceRepository.saveAndFlush(any()) } answers { firstArg() }
        every { cellRepository.saveAndFlush(any()) } answers { firstArg() }
        every { quotaService.personalUsage(USER_ID) } returns AppQuotaUsage(0, 2, 0, 2048, 0, 1)
    }

    @Test
    fun `서비스를 만들면 앱의 모든 환경에 칸이 생긴다`() {
        val request = createRequest()
        val cell = slot<AppCell>()
        every { cellRepository.saveAndFlush(capture(cell)) } answers { firstArg() }

        val response = service().create(UserActor(USER_ID), GRN, request)

        assertEquals("backend", response.name)
        assertEquals("web", response.type)
        assertEquals(AppCellId(response.id, app.environments.single().id), cell.captured.id)
        verify(exactly = 1) { cellRepository.saveAndFlush(any()) }
    }

    @Test
    fun `승인되지 않은 팀의 앱에는 서비스를 만들 수 없다`() {
        val teamApp = App(APP_ID, "앱", Owner.Team(TEAM_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { appRepository.findById(APP_ID) } returns Optional.of(teamApp)
        every { memberships.findRole(TEAM_ID, USER_ID) } returns TeamRole.LEADER
        every { teamService.findById(TEAM_ID) } returns Team(TEAM_ID, "팀", TeamStatus.PENDING)

        val error = assertThrows<BusinessException> { service().create(UserActor(USER_ID), "grn:$TEAM_ID:$APP_ID", createRequest()) }

        assertEquals(ErrorCode.TEAM_NOT_APPROVED, error.errorCode)
    }

    @Test
    fun `일반 팀원은 서비스를 만들 수 없다`() {
        val teamApp = App(APP_ID, "앱", Owner.Team(TEAM_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { appRepository.findById(APP_ID) } returns Optional.of(teamApp)
        every { memberships.findRole(TEAM_ID, USER_ID) } returns TeamRole.MEMBER

        val error = assertThrows<BusinessException> { service().create(UserActor(USER_ID), "grn:$TEAM_ID:$APP_ID", createRequest()) }

        assertEquals(ErrorCode.ACCESS_DENIED, error.errorCode)
    }

    @Test
    fun `worker는 공개 주소나 서브도메인을 가질 수 없다`() {
        val publicWorker = createRequest(type = "worker", isPublic = true)
        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, publicWorker) }.errorCode,
        )

        val subdomainWorker = createRequest(type = "worker", subdomain = "worker-app")
        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, subdomainWorker) }.errorCode,
        )
    }

    @Test
    fun `공개 web은 서브도메인이 필요하다`() {
        val request = createRequest(isPublic = true, subdomain = null)

        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, request) }.errorCode,
        )
    }

    @Test
    fun `비공개 web은 서브도메인을 가질 수 없다`() {
        val request = createRequest(isPublic = false, subdomain = "welcome-api")

        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, request) }.errorCode,
        )
    }

    @Test
    fun `같은 앱 안의 이름 중복은 ALREADY_EXISTS다`() {
        every { serviceRepository.existsByAppIdAndName(APP_ID, "backend") } returns true

        assertEquals(
            ErrorCode.ALREADY_EXISTS,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, createRequest()) }.errorCode,
        )
    }

    @Test
    fun `앱당 서비스 5개를 넘으면 QUOTA_EXCEEDED다`() {
        every { serviceRepository.countByAppId(APP_ID) } returns 5

        assertEquals(
            ErrorCode.QUOTA_EXCEEDED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, createRequest()) }.errorCode,
        )
    }

    @Test
    fun `새 칸의 메모리 합계가 한도를 넘으면 QUOTA_EXCEEDED다`() {
        every { quotaService.personalUsage(USER_ID) } returns AppQuotaUsage(0, 2, 2048, 2048, 0, 1)

        assertEquals(
            ErrorCode.QUOTA_EXCEEDED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, createRequest()) }.errorCode,
        )
    }

    @Test
    fun `워커가 상시 실행 한도를 넘으면 QUOTA_EXCEEDED다`() {
        every { quotaService.personalUsage(USER_ID) } returns AppQuotaUsage(0, 2, 0, 2048, 1, 1)

        assertEquals(
            ErrorCode.QUOTA_EXCEEDED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, createRequest(type = "worker")) }.errorCode,
        )
    }

    @Test
    fun `GitHub 소스는 연결과 저장소를 다시 확인한다`() {
        val source = CreateServiceSourceRequest.Github("ghc-4p8w2k9m1xza", "example-org/welcome", "backend", listOf("backend/**"))
        every { githubConnectionQueryService.verifyForService("ghc-4p8w2k9m1xza", Owner.User(USER_ID), "example-org/welcome") } returns
            GithubRepositoryInfo("example-org/welcome", false, "main")

        service().create(UserActor(USER_ID), GRN, createRequest(source = source))

        verify { githubConnectionQueryService.verifyForService("ghc-4p8w2k9m1xza", Owner.User(USER_ID), "example-org/welcome") }
    }

    @Test
    fun `이미지 소스의 레지스트리 인증 정보는 암호화해 저장한다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val source =
            CreateServiceSourceRequest.Image(
                "registry.example.test/team/image:1",
                RegistryAuthRequest("user", "pass"),
            )

        val response = service(AppRegistryAuthCipher(key)).create(UserActor(USER_ID), GRN, createRequest(source = source))

        assertEquals("backend", response.name)
    }

    @Test
    fun `레지스트리 인증 정보를 암호화할 수 없으면 503이다`() {
        val source = CreateServiceSourceRequest.Image("registry.example.test/team/image:1", RegistryAuthRequest("user", "pass"))

        val error =
            assertThrows<BusinessException> { service(cipher = null).create(UserActor(USER_ID), GRN, createRequest(source = source)) }

        assertEquals(ErrorCode.REGISTRY_AUTH_NOT_CONFIGURED, error.errorCode)
    }

    @Test
    fun `호스트가 없는 이미지 참조의 레지스트리 인증 정보는 VALIDATION_FAILED다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        for (image in listOf("nginx", "user/app")) {
            val source = CreateServiceSourceRequest.Image(image, RegistryAuthRequest("user", "pass"))

            val error =
                assertThrows<BusinessException> {
                    service(
                        AppRegistryAuthCipher(key),
                    ).create(UserActor(USER_ID), GRN, createRequest(source = source))
                }

            assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
        }
    }

    @Test
    fun `이미 쓰는 서브도메인은 ALREADY_EXISTS다`() {
        every { subdomainAvailabilityService.check("taken-name") } returns SubdomainAvailabilityResponse(false, "taken")

        val request = createRequest(isPublic = true, subdomain = "taken-name")

        assertEquals(
            ErrorCode.ALREADY_EXISTS,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, request) }.errorCode,
        )
    }

    @Test
    fun `예약어 서브도메인은 VALIDATION_FAILED다`() {
        every { subdomainAvailabilityService.check("www") } returns SubdomainAvailabilityResponse(false, "reserved")

        val request = createRequest(isPublic = true, subdomain = "www")

        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertThrows<BusinessException> { service().create(UserActor(USER_ID), GRN, request) }.errorCode,
        )
    }

    private fun createRequest(
        name: String = "backend",
        type: String = "web",
        source: CreateServiceSourceRequest = CreateServiceSourceRequest.Archive,
        isPublic: Boolean = false,
        subdomain: String? = null,
    ) = CreateServiceRequest(name = name, type = type, source = source, isPublic = isPublic, subdomain = subdomain)

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
        const val APP_ID = "app-5r8t2y6w3kqm"
        const val GRN = "grn:$USER_ID:$APP_ID"
    }
}
