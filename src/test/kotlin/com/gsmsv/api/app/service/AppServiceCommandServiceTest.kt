package com.gsmsv.api.app.service

import com.gsmsv.api.app.crypto.AppRegistryAuthCipher
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.dto.CreateServiceRequest
import com.gsmsv.api.app.dto.CreateServiceSourceRequest
import com.gsmsv.api.app.dto.RegistryAuthRequest
import com.gsmsv.api.app.dto.ServiceDetailResponse
import com.gsmsv.api.app.dto.SubdomainAvailabilityResponse
import com.gsmsv.api.app.dto.UpdateServiceRequest
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppQuotaLock
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.github.client.GithubRepositoryInfo
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.json.Patchable
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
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
    private val subResourceLoader = SubResourceLoader(loader)
    private val appReader = AppResourceReader(appRepository)
    private val serviceRepository = mockk<AppServiceRepository>()
    private val serviceReader = AppServiceResourceReader(serviceRepository)
    private val queryService = mockk<AppServiceQueryService>()
    private val teamService = mockk<TeamService>()
    private val quotaLock = mockk<AppQuotaLock>(relaxed = true)
    private val quotaService = mockk<AppQuotaService>()
    private val cellRepository = mockk<AppCellRepository>()
    private val githubConnectionQueryService = mockk<GithubConnectionQueryService>()
    private val subdomainAvailabilityService = mockk<SubdomainAvailabilityService>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val operationService = mockk<OperationService>()
    private val app = App(APP_ID, "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))

    private fun service(cipher: AppRegistryAuthCipher? = null) =
        AppServiceCommandService(
            loader,
            subResourceLoader,
            appReader,
            serviceReader,
            queryService,
            teamService,
            quotaLock,
            quotaService,
            serviceRepository,
            cellRepository,
            githubConnectionQueryService,
            subdomainAvailabilityService,
            auditRecorder,
            operationService,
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
                Patchable.of(RegistryAuthRequest("user", "pass")),
            )

        val response = service(AppRegistryAuthCipher(key)).create(UserActor(USER_ID), GRN, createRequest(source = source))

        assertEquals("backend", response.name)
    }

    @Test
    fun `레지스트리 인증 정보를 암호화할 수 없으면 503이다`() {
        val source =
            CreateServiceSourceRequest.Image("registry.example.test/team/image:1", Patchable.of(RegistryAuthRequest("user", "pass")))

        val error =
            assertThrows<BusinessException> { service(cipher = null).create(UserActor(USER_ID), GRN, createRequest(source = source)) }

        assertEquals(ErrorCode.REGISTRY_AUTH_NOT_CONFIGURED, error.errorCode)
    }

    @Test
    fun `호스트가 없는 이미지 참조의 레지스트리 인증 정보는 VALIDATION_FAILED다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        for (image in listOf("nginx", "user/app")) {
            val source = CreateServiceSourceRequest.Image(image, Patchable.of(RegistryAuthRequest("user", "pass")))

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
    fun `비어 있는 레지스트리 인증 정보는 VALIDATION_FAILED다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val source = CreateServiceSourceRequest.Image("registry.example.test/team/image:1", Patchable.of(RegistryAuthRequest(" ", "pass")))

        val error =
            assertThrows<BusinessException> {
                service(AppRegistryAuthCipher(key)).create(UserActor(USER_ID), GRN, createRequest(source = source))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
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

    @Test
    fun `서비스 수정은 보낸 필드만 바꾼다`() {
        val service = webService()
        stubForUpdate(service)

        val response = service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(startCommand = Patchable.of("run.sh")))

        assertEquals("run.sh", service.startCommand)
        assertEquals(false, service.isPublic)
        assertEquals("backend", response.detail.name)
    }

    @Test
    fun `아무 필드도 보내지 않으면 VALIDATION_FAILED다`() {
        val service = webService()
        stubForUpdate(service)

        assertEquals(
            ErrorCode.VALIDATION_FAILED,
            assertThrows<BusinessException> { service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest()) }.errorCode,
        )
    }

    @Test
    fun `수정 요청의 공백뿐인 이름은 VALIDATION_FAILED다`() {
        val service = webService()
        stubForUpdate(service)

        val error =
            assertThrows<BusinessException> {
                service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(name = "   "))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    @Test
    fun `삭제 중인 서비스는 수정할 수 없다`() {
        val service = webService()
        service.beginDeletion()
        stubForUpdate(service)

        val error =
            assertThrows<BusinessException> {
                service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(startCommand = Patchable.of("run.sh")))
            }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
    }

    @Test
    fun `비공개 web에 서브도메인을 보내면 VALIDATION_FAILED다`() {
        val service = webService(isPublic = false)
        stubForUpdate(service, subdomain = null)

        val error =
            assertThrows<BusinessException> {
                service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(subdomain = Patchable.of("welcome-api")))
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    @Test
    fun `서브도메인을 바꾸면 production 칸에 저장하고 중복을 다시 검사한다`() {
        val service = webService(isPublic = true)
        val cell = stubForUpdate(service, subdomain = "old-name")
        every { subdomainAvailabilityService.check("new-name") } returns SubdomainAvailabilityResponse(true, null)

        service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(subdomain = Patchable.of("new-name")))

        assertEquals("new-name", cell.productionSubdomain)
        verify { subdomainAvailabilityService.check("new-name") }
    }

    @Test
    fun `쓰던 서브도메인을 그대로 보내면 예약어가 됐어도 다시 검사하지 않는다`() {
        val service = webService(isPublic = true)
        val cell = stubForUpdate(service, subdomain = "ftp")
        every { serviceRepository.saveAndFlush(service) } returns service

        service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(subdomain = Patchable.of("ftp")))

        assertEquals("ftp", cell.productionSubdomain)
        verify(exactly = 0) { subdomainAvailabilityService.check(any()) }
    }

    @Test
    fun `소스를 바꾸면 GitHub 연결을 다시 확인하고 감사 로그를 남긴다`() {
        val service = webService(source = AppServiceSource.Archive)
        stubForUpdate(service)
        val newSource = CreateServiceSourceRequest.Github("ghc-4p8w2k9m1xza", "example-org/welcome", null, emptyList())
        every { githubConnectionQueryService.verifyForService("ghc-4p8w2k9m1xza", Owner.User(USER_ID), "example-org/welcome") } returns
            GithubRepositoryInfo("example-org/welcome", false, "main")

        service().update(UserActor(USER_ID), GRN, SERVICE_ID, UpdateServiceRequest(source = newSource))

        assertEquals(AppServiceSource.Github("ghc-4p8w2k9m1xza", "example-org/welcome", null, emptyList()), service.source)
        verify { auditRecorder.record(UserActor(USER_ID), AuditEventType.APP_SERVICE_SOURCE_CHANGE, any(), any()) }
    }

    @Test
    fun `이미지 레지스트리 인증 정보를 보내지 않으면 그대로 유지한다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val cipher = AppRegistryAuthCipher(key)
        val auth = cipher.encrypt("registry.example.test", "user", "pass")
        val service = webService(source = AppServiceSource.Image("registry.example.test/team/image:1", auth))
        stubForUpdate(service)
        val request = UpdateServiceRequest(source = CreateServiceSourceRequest.Image("registry.example.test/team/image:1"))

        service(cipher).update(UserActor(USER_ID), GRN, SERVICE_ID, request)

        assertEquals(true, (service.source as AppServiceSource.Image).hasRegistryAuth)
    }

    @Test
    fun `이미지 레지스트리 인증 정보를 null로 보내면 지운다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val cipher = AppRegistryAuthCipher(key)
        val auth = cipher.encrypt("registry.example.test", "user", "pass")
        val service = webService(source = AppServiceSource.Image("registry.example.test/team/image:1", auth))
        stubForUpdate(service)
        val request =
            UpdateServiceRequest(source = CreateServiceSourceRequest.Image("registry.example.test/team/image:1", Patchable.of(null)))

        service(cipher).update(UserActor(USER_ID), GRN, SERVICE_ID, request)

        assertEquals(false, (service.source as AppServiceSource.Image).hasRegistryAuth)
        verify { auditRecorder.record(UserActor(USER_ID), AuditEventType.APP_SERVICE_REGISTRY_AUTH_CHANGE, any(), any()) }
    }

    @Test
    fun `레지스트리 주소가 바뀌는데 인증 정보를 보내지 않으면 VALIDATION_FAILED다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val cipher = AppRegistryAuthCipher(key)
        val auth = cipher.encrypt("registry.example.test", "user", "pass")
        val service = webService(source = AppServiceSource.Image("registry.example.test/team/image:1", auth))
        stubForUpdate(service)
        val request = UpdateServiceRequest(source = CreateServiceSourceRequest.Image("other.example.test/team/image:1"))

        val error = assertThrows<BusinessException> { service(cipher).update(UserActor(USER_ID), GRN, SERVICE_ID, request) }

        assertEquals(ErrorCode.VALIDATION_FAILED, error.errorCode)
    }

    @Test
    fun `서비스 삭제는 작업을 등록하고 상태를 deleting으로 바꾼다`() {
        val service = webService()
        stubForUpdate(service)
        val operation =
            Operation(
                "op-7w8k9q0p1a2s",
                OperationType.SERVICE_DELETE,
                "grn:$USER_ID:$APP_ID/$SERVICE_ID",
                app.owner,
                USER_ID,
                Instant.now(),
            )
        every { operationService.register(OperationType.SERVICE_DELETE, app, service, USER_ID) } returns operation

        val response = service().beginDeletion(UserActor(USER_ID), GRN, SERVICE_ID, service.name, USER_ID)

        assertEquals("deleting", response.resource.status)
        assertEquals(operation.id, response.operation.id)
    }

    @Test
    fun `확인 이름이 다르면 서비스 삭제 작업을 등록하지 않는다`() {
        val service = webService()
        stubForUpdate(service)

        val error = assertThrows<BusinessException> { service().beginDeletion(UserActor(USER_ID), GRN, SERVICE_ID, "다른 이름", USER_ID) }

        assertEquals(ErrorCode.CONFIRMATION_MISMATCH, error.errorCode)
        verify(exactly = 0) { operationService.register(any(), any<App>(), any<AppService>(), any()) }
    }

    @Test
    fun `이미 삭제 중인 서비스는 다시 삭제하지 않는다`() {
        val service = webService()
        service.beginDeletion()
        stubForUpdate(service)

        val error = assertThrows<BusinessException> { service().beginDeletion(UserActor(USER_ID), GRN, SERVICE_ID, service.name, USER_ID) }

        assertEquals(ErrorCode.CONFLICT, error.errorCode)
    }

    @Test
    fun `서비스 삭제가 끝나면 서비스를 지운다`() {
        val service = webService()
        every { serviceRepository.delete(service) } returns Unit

        service().finishDeletion(service)

        verify { serviceRepository.delete(service) }
    }

    private fun webService(
        id: String = SERVICE_ID,
        isPublic: Boolean = false,
        source: AppServiceSource = AppServiceSource.Archive,
    ) = AppService(id, app, "backend", AppServiceType.WEB, source, null, isPublic)

    /** [subdomain]을 production 칸에 미리 넣고, update/delete가 쓰는 기본 mock을 깐다. 칸을 돌려준다 */
    private fun stubForUpdate(
        service: AppService,
        subdomain: String? = null,
    ): AppCell {
        every { serviceRepository.findForUpdate(service.id) } returns service
        val cell = AppCell.of(service, app.environments.single(), subdomain)
        every { cellRepository.findByServiceIdAndEnvironmentName(service.id, "production") } returns cell
        every { queryService.get(any(), any(), any()) } answers {
            ServiceDetailResponse.from(thirdArg(), cell.productionSubdomain, emptyMap())
        }
        return cell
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
        const val SERVICE_ID = "service-6b1n5m9k"
    }
}
