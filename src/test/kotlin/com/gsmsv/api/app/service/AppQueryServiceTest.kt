package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.AuthorizationPolicy
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.PermissionsResolver
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.TeamMembershipReader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.dto.UserSummary
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppQueryServiceTest {
    private val loader = mockk<ServiceResourceLoader>()
    private val reader = mockk<AppResourceReader>()
    private val permissions = mockk<PermissionsResolver>()
    private val users = mockk<UserService>()
    private val teams = mockk<TeamService>()
    private val environments = mockk<AppEnvironmentRepository>()
    private val service = AppQueryService(loader, reader, permissions, users, teams, environments)
    private val actor = UserActor(USER_ID)

    @Test
    fun `개인 앱은 생성 최신 순으로 커서 페이지를 나눈다`() {
        val old = app("app-aaaaaaaaaaaa", 1)
        val middle = app("app-bbbbbbbbbbbb", 2)
        val newest = app("app-cccccccccccc", 3)
        every { loader.listVisible(actor, reader, Owner.User(USER_ID)) } returns listOf(old, newest, middle)
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to summary())
        every { users.findActiveNamesByIds(any()) } returns mapOf(USER_ID to "홍길동")
        every { permissions.resolve(actor, any<App>(), any()) } returns permissionMap()

        val first = service.list(actor, Owner.User(USER_ID), CursorPageRequest(limit = 2))
        assertEquals(listOf(newest.id, middle.id), first.items.map { it.id })
        assertNotNull(first.nextCursor)
        assertEquals(
            "홍길동",
            first.items
                .first()
                .owner.name,
        )
        assertEquals(permissionMap(), first.items.first().permissions)

        val second = service.list(actor, Owner.User(USER_ID), CursorPageRequest(cursor = first.nextCursor, limit = 2))
        assertEquals(listOf(old.id), second.items.map { it.id })
        assertNull(second.nextCursor)
    }

    @Test
    fun `팀 앱 목록은 그 팀 소유자로만 조회한다`() {
        val team = Team(TEAM_ID, "개발팀")
        val app = app("app-aaaaaaaaaaaa", 1, Owner.Team(TEAM_ID))
        every { loader.listVisible(actor, reader, Owner.Team(TEAM_ID)) } returns listOf(app)
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to summary())
        every { users.findActiveNamesByIds(any()) } returns mapOf(USER_ID to "홍길동")
        every { teams.findById(TEAM_ID) } returns team
        every { permissions.resolve(actor, app, any()) } returns permissionMap()

        val item = service.list(actor, Owner.Team(TEAM_ID), CursorPageRequest()).items.single()

        assertEquals("개발팀", item.owner.name)
        assertEquals("team", item.owner.type.value)
        verify(exactly = 1) { loader.listVisible(actor, reader, Owner.Team(TEAM_ID)) }
    }

    @Test
    fun `owner가 없으면 볼 수 있는 앱 전부를 항목별 소유자 이름과 함께 돌려준다`() {
        val personal = app("app-aaaaaaaaaaaa", 1)
        val teamApp = app("app-bbbbbbbbbbbb", 2, Owner.Team(TEAM_ID))
        every { loader.listVisible(actor, reader, null) } returns listOf(personal, teamApp)
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to summary())
        every { users.findActiveNamesByIds(any()) } returns emptyMap()
        every { teams.findById(TEAM_ID) } returns Team(TEAM_ID, "개발팀")
        every { permissions.resolve(actor, any<App>(), any()) } returns permissionMap()

        val items = service.list(actor, null, CursorPageRequest()).items

        assertEquals(listOf("개발팀", "홍길동"), items.map { it.owner.name })
        assertEquals(listOf(null, null), items.map { it.createdBy })
    }

    @Test
    fun `owner가 팀이면 팀원과 관리자만 보고 팀원이 아니면 404다`() {
        val app = app("app-aaaaaaaaaaaa", 1, Owner.Team(TEAM_ID))
        val membership = mockk<TeamMembershipReader>()
        val query =
            AppQueryService(
                ServiceResourceLoader(AuthorizationPolicy(membership), mockk(relaxed = true)),
                reader,
                permissions,
                users,
                teams,
                environments,
            )
        val admin = AdminActor(USER_ID)
        every { reader.type } returns ResourceType.APP
        every { reader.findAll() } returns listOf(app, app("app-bbbbbbbbbbbb", 2))
        every { reader.findAllByOwners(any()) } returns listOf(app)
        every { users.findSummariesByIds(any()) } returns emptyMap()
        every { users.findActiveNamesByIds(any()) } returns emptyMap()
        every { teams.findById(TEAM_ID) } returns Team(TEAM_ID, "개발팀")
        every { permissions.resolve(any(), any<App>(), any()) } returns permissionMap()

        every { membership.findMemberships(USER_ID) } returns mapOf(TEAM_ID to TeamRole.MEMBER)
        assertEquals(listOf(app.id), query.list(actor, Owner.Team(TEAM_ID), CursorPageRequest()).items.map { it.id })
        assertEquals(listOf(app.id), query.list(admin, Owner.Team(TEAM_ID), CursorPageRequest()).items.map { it.id })

        every { membership.findMemberships(USER_ID) } returns emptyMap()
        val error = assertThrows<BusinessException> { query.list(actor, Owner.Team(TEAM_ID), CursorPageRequest()) }
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `상세는 기본 환경과 빈 하위 목록 및 실제 permissions를 반환한다`() {
        val app = app("app-aaaaaaaaaaaa", 1)
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to summary())
        every { permissions.resolve(actor, app, listOf(Action.VIEW, Action.UPDATE, Action.EXTEND, Action.DELETE)) } returns permissionMap()
        every { environments.findAllByAppId(app.id) } returns listOf(AppEnvironment("env-abcdefgh", app, "production"))
        every { users.findActiveNamesByIds(any()) } returns mapOf(USER_ID to "홍길동")

        val detail = service.get(actor, app)

        assertEquals("creating", detail.status)
        assertEquals("홍길동", detail.createdBy?.name)
        assertEquals("production", detail.envs.single().name)
        assertEquals(emptyList(), detail.services)
        assertEquals(emptyList(), detail.domains)
        assertEquals(emptyList(), detail.deployments)
        assertEquals(permissionMap(), detail.permissions)
    }

    @Test
    fun `팀원 상세 permissions는 권한 규칙표의 결과와 같다`() {
        val app = app("app-aaaaaaaaaaaa", 1, Owner.Team(TEAM_ID))
        val membership = mockk<TeamMembershipReader>()
        val policy = AuthorizationPolicy(membership)
        val query = AppQueryService(loader, reader, PermissionsResolver(policy), users, teams, environments)
        every { membership.findRole(TEAM_ID, USER_ID) } returns TeamRole.MEMBER
        every { users.findSummariesByIds(any()) } returns mapOf(USER_ID to summary())
        every { teams.findById(TEAM_ID) } returns Team(TEAM_ID, "개발팀")
        every { environments.findAllByAppId(app.id) } returns emptyList()
        every { users.findActiveNamesByIds(any()) } returns emptyMap()

        val result = query.get(actor, app)

        assertNull(result.createdBy)

        assertEquals(mapOf("view" to true, "update" to false, "extend" to true, "delete" to false), result.permissions)
    }

    private fun app(
        id: String,
        day: Int,
        owner: Owner = Owner.User(USER_ID),
    ) = App(id, "앱", owner, USER_ID, Instant.parse("2027-01-01T00:00:00Z"), Instant.parse("2026-11-0${day}T00:00:00Z"))

    private fun summary() = UserSummary(USER_ID, "홍길동", "example@example.com")

    private fun permissionMap() = mapOf("view" to true, "update" to true, "extend" to true, "delete" to false)

    companion object {
        private const val USER_ID = "user-a1b2c3d4e5f6"
        private const val TEAM_ID = "team-4p8w2k9m1xza"
    }
}
