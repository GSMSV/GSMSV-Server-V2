package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.dto.CreateAppResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppQuotaLock
import com.gsmsv.api.app.repository.AppRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.database.service.LinkedDatabaseExtender
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.AuthorizationAuditLogger
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lifecycle.SYSTEM_OPERATION_CREATOR
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.user.dto.UserSummary
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppCommandServiceTest {
    private val repository = mockk<AppRepository>()
    private val quotaLock = mockk<AppQuotaLock>(relaxed = true)
    private val userService = mockk<UserService>()
    private val permissionsResolver = mockk<PermissionsResolver>()
    private val environments = mockk<AppEnvironmentRepository>()
    private val operations = mockk<OperationService>()
    private val queries = mockk<AppQueryService>()
    private val memberships = mockk<TeamMembershipReader>()
    private val loader = ServiceResourceLoader(AuthorizationPolicy(memberships), mockk<AuthorizationAuditLogger>(relaxed = true))
    private val reader = AppResourceReader(repository)
    private val cells = mockk<AppCellRepository> { every { findDatabaseIdsByAppId(any()) } returns emptyList() }
    private val linkedDatabases = mockk<LinkedDatabaseExtender>(relaxed = true)
    private val notifications = mockk<NotificationSender>(relaxed = true)
    private val service =
        AppCommandService(
            repository,
            quotaLock,
            userService,
            permissionsResolver,
            environments,
            operations,
            queries,
            loader,
            reader,
            cells,
            linkedDatabases,
            notifications,
            Clock.fixed(NOW, ZoneOffset.UTC),
        )
    private val user = AuthenticatedUser(USER_ID, Role.USER)

    init {
        every { repository.countByOwnerTypeAndOwnerId(any(), any()) } returns 0
        every { repository.save(any()) } answers { firstArg() }
        every { repository.saveAndFlush(any()) } answers { firstArg() }
        every { queries.get(UserActor(USER_ID), any()) } answers {
            CreateAppResponse.from(secondArg(), "사용자", "사용자", mapOf("update" to true, "delete" to true))
        }
        every { queries.get(AdminActor(USER_ID), any()) } answers {
            CreateAppResponse.from(secondArg(), "사용자", "사용자", mapOf("update" to true, "delete" to true))
        }
        every { userService.findSummariesByIds(listOf(USER_ID)) } returns
            mapOf(USER_ID to UserSummary(USER_ID, "만든 사람", "creator@example.com"))
        every { permissionsResolver.resolve(any(), any<App>(), any()) } returns
            mapOf("view" to true, "update" to true, "extend" to true, "delete" to true)
    }

    @Test
    fun `앱 이름 수정은 이름만 변경하고 소유자와 GRN은 유지한다`() {
        val app = App("app-5r8t2y6w3kqm", "이전 이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { repository.findForUpdate(app.id) } returns app
        val updated = service.rename(UserActor(USER_ID), "grn:$USER_ID:${app.id}", "  새 이름  ")

        assertEquals("새 이름", updated.name)
        assertEquals(USER_ID, updated.owner.id)
        assertEquals("grn:$USER_ID:app-5r8t2y6w3kqm", updated.grn)
        verify(exactly = 1) { repository.saveAndFlush(app) }
        verify(exactly = 1) { repository.findForUpdate(app.id) }
    }

    @Test
    fun `앱 이름 수정은 잘못된 이름을 거절한다`() {
        val app = App("app-5r8t2y6w3kqm", "이전 이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { repository.findForUpdate(app.id) } returns app
        for (name in listOf(" ", "가".repeat(31))) {
            assertEquals(
                ErrorCode.VALIDATION_FAILED,
                assertThrows<BusinessException> { service.rename(UserActor(USER_ID), "grn:$USER_ID:${app.id}", name) }.errorCode,
            )
        }
        verify(exactly = 0) { repository.saveAndFlush(any()) }
    }

    @Test
    fun `앱 삭제를 시작하면 상태와 작업을 함께 등록한다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { repository.findForUpdate(app.id) } returns app
        val operation = Operation("op-7w8k9q0p1a2s", OperationType.APP_DELETE, "grn:$USER_ID:${app.id}", app.owner, USER_ID, Instant.now())
        every { operations.register(OperationType.APP_DELETE, app, USER_ID) } returns operation

        val started = service.beginDeletion(UserActor(USER_ID), "grn:$USER_ID:${app.id}", USER_ID, app.name)

        assertEquals("deleting", started.resource.status)
        assertEquals(operation.id, started.operation.id)
        verify { operations.register(OperationType.APP_DELETE, app, USER_ID) }
        verify(exactly = 1) { repository.findForUpdate(app.id) }
    }

    @Test
    fun `팀 앱 수정은 팀장과 DevOps 및 관리자에게만 허용한다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.Team(TEAM_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { repository.findForUpdate(app.id) } returns app
        every { memberships.findRole(TEAM_ID, USER_ID) } returns TeamRole.MEMBER
        val grn = "grn:$TEAM_ID:${app.id}"

        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows<BusinessException> { service.rename(UserActor(USER_ID), grn, "새 이름") }.errorCode)
        for (role in listOf(TeamRole.LEADER, TeamRole.DEVOPS)) {
            every { memberships.findRole(TEAM_ID, USER_ID) } returns role
            assertEquals("새 이름", service.rename(UserActor(USER_ID), grn, "새 이름").name)
        }
        assertEquals("새 이름", service.rename(AdminActor(USER_ID), grn, "새 이름").name)
    }

    @Test
    fun `확인 이름이 다르면 앱 삭제 작업을 등록하지 않는다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { repository.findForUpdate(app.id) } returns app

        val error =
            assertThrows<BusinessException> {
                service.beginDeletion(UserActor(USER_ID), "grn:$USER_ID:${app.id}", USER_ID, "다른 이름")
            }

        assertEquals(ErrorCode.CONFIRMATION_MISMATCH, error.errorCode)
        verify(exactly = 0) { operations.register(any(), any<App>(), any()) }
    }

    @Test
    fun `일반 팀원은 팀 앱 삭제 작업을 등록할 수 없다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.Team(TEAM_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { repository.findForUpdate(app.id) } returns app
        every { memberships.findRole(TEAM_ID, USER_ID) } returns TeamRole.MEMBER

        val error =
            assertThrows<BusinessException> {
                service.beginDeletion(UserActor(USER_ID), "grn:$TEAM_ID:${app.id}", USER_ID, app.name)
            }

        assertEquals(ErrorCode.ACCESS_DENIED, error.errorCode)
        verify(exactly = 0) { operations.register(any(), any<App>(), any()) }
    }

    @Test
    fun `삭제 작업이 진행 중인 앱은 다시 수정하거나 삭제하지 않는다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        app.beginDeletion()
        every { repository.findForUpdate(app.id) } returns app
        every { operations.hasUnfinished(app, setOf(OperationType.APP_DELETE)) } returns true

        val renameError = assertThrows<BusinessException> { service.rename(UserActor(USER_ID), "grn:$USER_ID:${app.id}", "새 이름") }
        assertEquals(ErrorCode.CONFLICT, renameError.errorCode)
        assertEquals(
            ErrorCode.CONFLICT,
            assertThrows<BusinessException> {
                service.beginDeletion(
                    UserActor(USER_ID),
                    "grn:$USER_ID:${app.id}",
                    USER_ID,
                    app.name,
                )
            }.errorCode,
        )
        verify(exactly = 0) { operations.register(any(), any<App>(), any()) }
    }

    @Test
    fun `지난 삭제가 실패해 삭제 중에 남은 앱은 다시 삭제 작업을 등록한다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        app.beginDeletion()
        every { repository.findForUpdate(app.id) } returns app
        every { operations.hasUnfinished(app, setOf(OperationType.APP_DELETE)) } returns false
        every { operations.register(OperationType.APP_DELETE, app, USER_ID) } returns
            Operation("op-7w8k9q0p1a2s", OperationType.APP_DELETE, "grn:$USER_ID:${app.id}", app.owner, USER_ID, Instant.now())

        service.beginDeletion(UserActor(USER_ID), "grn:$USER_ID:${app.id}", USER_ID, app.name)

        assertEquals("deleting", app.status)
        verify { operations.register(OperationType.APP_DELETE, app, USER_ID) }
    }

    @Test
    fun `앱 삭제 작업은 환경을 먼저 지우고 앱을 지운다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        every { environments.deleteAllByAppId(app.id) } returns 1
        every { repository.delete(app) } returns Unit

        service.finishDeletion(app)

        io.mockk.verifyOrder {
            environments.deleteAllByAppId(app.id)
            repository.delete(app)
        }
        verify { notifications.send(app.owner, match { it.category == NotificationCategory.DELETED }) }
    }

    @Test
    fun `만료 삭제는 확인 이름 없이 시스템 이름으로 삭제 작업을 등록한다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, NOW.minus(Duration.ofDays(3)))
        every { operations.register(OperationType.APP_DELETE, app, SYSTEM_OPERATION_CREATOR) } returns
            Operation("op-7w8k9q0p1a2s", OperationType.APP_DELETE, "grn:$USER_ID:${app.id}", app.owner, SYSTEM_OPERATION_CREATOR, NOW)

        service.beginExpiryDeletion(app)

        assertEquals("deleting", app.status)
        verify { operations.register(OperationType.APP_DELETE, app, SYSTEM_OPERATION_CREATOR) }
    }

    @Test
    fun `앱 연장은 공통 규칙으로 늘리고 연결 DB를 같은 만료 시각까지 함께 늘린다`() {
        val expiresAt = NOW.plus(Duration.ofDays(5))
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.Team(TEAM_ID), USER_ID, expiresAt)
        every { repository.findForUpdate(app.id) } returns app
        every { memberships.findRole(TEAM_ID, USER_ID) } returns TeamRole.MEMBER
        every { cells.findDatabaseIdsByAppId(app.id) } returns listOf("db-a1b2c3d4e5f6")

        val response = service.extend(UserActor(USER_ID), "grn:$TEAM_ID:${app.id}")

        assertEquals(expiresAt.plus(Duration.ofDays(14)), app.expiresAt)
        assertEquals(app.expiresAt, response.expiresAt)
        verify { linkedDatabases.extendUntil(UserActor(USER_ID), listOf("grn:$TEAM_ID:db-a1b2c3d4e5f6"), app.expiresAt) }
    }

    @Test
    fun `정지된 앱을 연장하면 지금부터 14일이 되고 정지가 풀린다`() {
        val app = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, NOW.minus(Duration.ofDays(1)))
        app.suspend()
        every { repository.findForUpdate(app.id) } returns app

        service.extend(UserActor(USER_ID), "grn:$USER_ID:${app.id}")

        assertEquals(NOW.plus(Duration.ofDays(14)), app.expiresAt)
        assertEquals(false, app.isSuspended)
    }

    @Test
    fun `만료 7일 전보다 이르거나 삭제 중인 앱은 연장하지 않는다`() {
        val early = App("app-5r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, NOW.plus(Duration.ofDays(8)))
        val deleting = App("app-7r8t2y6w3kqm", "이름", Owner.User(USER_ID), USER_ID, NOW).apply { beginDeletion() }
        every { repository.findForUpdate(early.id) } returns early
        every { repository.findForUpdate(deleting.id) } returns deleting

        val tooEarly = assertThrows<BusinessException> { service.extend(UserActor(USER_ID), "grn:$USER_ID:${early.id}") }
        val conflict = assertThrows<BusinessException> { service.extend(UserActor(USER_ID), "grn:$USER_ID:${deleting.id}") }

        assertEquals(ErrorCode.EXTENSION_NOT_YET_AVAILABLE, tooEarly.errorCode)
        assertEquals(ErrorCode.CONFLICT, conflict.errorCode)
        verify(exactly = 0) { linkedDatabases.extendUntil(any(), any(), any()) }
    }

    @Test
    fun `개인 앱은 본인 소유이고 기본 환경과 상세 응답을 만든다`() {
        val before = Instant.now()
        val response = service.createPersonalApp(user, "  같은 이름  ")
        val saved = slot<App>()
        verify { repository.save(capture(saved)) }

        assertEquals(Owner.User(USER_ID), saved.captured.owner)
        assertEquals(USER_ID, saved.captured.createdByUserId)
        assertEquals("같은 이름", response.name)
        assertEquals("grn:$USER_ID:${response.id}", response.grn)
        assertEquals(USER_ID, response.owner.id)
        assertEquals("만든 사람", response.owner.name)
        assertEquals("만든 사람", response.createdBy?.name)
        assertEquals("production", response.envs.single().name)
        assertEquals(
            saved.captured.environments
                .single()
                .id,
            response.envs.single().id,
        )
        assertTrue(response.services.isEmpty() && response.domains.isEmpty() && response.deployments.isEmpty())
        assertTrue(response.expiresAt in before.plus(Duration.ofDays(14))..Instant.now().plus(Duration.ofDays(14)))
    }

    @Test
    fun `팀 앱은 팀 소유이고 개인 앱 개수와 별도로 센다`() {
        val team = Team(TEAM_ID, "우리 팀", TeamStatus.APPROVED)
        val response = service.createTeamApp(user, team, "앱")
        val saved = slot<App>()
        verify { repository.countByOwnerTypeAndOwnerId(AppOwnerType.TEAM, TEAM_ID) }
        verify { quotaLock.lock(AppOwnerType.TEAM, TEAM_ID) }
        verify { repository.save(capture(saved)) }

        assertEquals(Owner.Team(TEAM_ID), saved.captured.owner)
        assertEquals("우리 팀", response.owner.name)
        assertEquals("production", response.envs.single().name)
        assertTrue(response.expiresAt in Instant.now().plus(Duration.ofDays(31)).minusSeconds(5)..Instant.now().plus(Duration.ofDays(31)))
    }

    @Test
    fun `관리자 개인 앱의 첫 만료는 31일 뒤다`() {
        val response = service.createPersonalApp(AuthenticatedUser(USER_ID, Role.ADMIN), "앱")
        assertTrue(response.expiresAt in Instant.now().plus(Duration.ofDays(31)).minusSeconds(5)..Instant.now().plus(Duration.ofDays(31)))
    }

    @Test
    fun `개인 두 개와 팀 네 개 한도에서 추가 생성을 막는다`() {
        every { repository.countByOwnerTypeAndOwnerId(AppOwnerType.USER, USER_ID) } returns 2
        val personalError = assertThrows<BusinessException> { service.createPersonalApp(user, "앱") }
        assertEquals(ErrorCode.QUOTA_EXCEEDED, personalError.errorCode)
        assertEquals(mapOf("limit" to 2L, "used" to 2L), personalError.details)
        every { repository.countByOwnerTypeAndOwnerId(AppOwnerType.TEAM, TEAM_ID) } returns 4
        val teamError = assertThrows<BusinessException> { service.createTeamApp(user, Team(TEAM_ID, "팀", TeamStatus.APPROVED), "앱") }
        assertEquals(ErrorCode.QUOTA_EXCEEDED, teamError.errorCode)
        assertEquals(mapOf("limit" to 4L, "used" to 4L), teamError.details)
        verify(exactly = 0) { repository.save(any()) }
    }

    @Test
    fun `앱 이름은 공백 제거 후 한 글자와 서른 글자를 허용한다`() {
        assertEquals("가", service.createPersonalApp(user, "  가  ").name)
        assertEquals("가".repeat(30), service.createPersonalApp(user, "  ${"가".repeat(30)}  ").name)
    }

    @Test
    fun `공백뿐인 이름과 서른한 글자는 검증 오류다`() {
        for (name in listOf("   ", "가".repeat(31))) {
            assertEquals(
                ErrorCode.VALIDATION_FAILED,
                assertThrows<BusinessException> { service.createPersonalApp(user, name) }.errorCode,
            )
        }
        verify(exactly = 0) { repository.save(any()) }
    }

    companion object {
        private val NOW: Instant = Instant.parse("2026-12-07T00:00:00Z")
        private const val USER_ID = "user-a1b2c3d4e5f6"
        private const val TEAM_ID = "team-4p8w2k9m1xza"
    }
}
