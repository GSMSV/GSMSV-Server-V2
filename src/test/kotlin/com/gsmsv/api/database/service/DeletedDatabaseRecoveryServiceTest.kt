package com.gsmsv.api.database.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.config.DatabaseBackupProperties
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.database.domain.DatabaseBackupKind
import com.gsmsv.api.database.domain.DatabaseEngine
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.service.TeamService
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.service.UserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class DeletedDatabaseRecoveryServiceTest {
    private val now = Instant.parse("2026-12-08T09:00:00Z")
    private val repository = mockk<DatabaseRepository>()
    private val operationService = mockk<OperationService>()
    private val auditRecorder = mockk<AuditRecorder>(relaxed = true)
    private val userService = mockk<UserService>()
    private val teamService = mockk<TeamService>()
    private val teamLoader = mockk<TeamLoader>()
    private val subResourceLoader = mockk<SubResourceLoader>()
    private val deletedReader = mockk<DeletedDatabaseResourceReader>()
    private val backupReader = mockk<DatabaseBackupResourceReader>()
    private val backupService = mockk<DatabaseBackupService>(relaxed = true)
    private val backupServiceProvider = mockk<ObjectProvider<DatabaseBackupService>>()
    private val provisionerProvider = mockk<ObjectProvider<SharedDatabaseProvisioner>>()
    private val actor = AdminActor(ADMIN)
    private val saved = slot<Database>()
    private val service =
        DeletedDatabaseRecoveryService(
            repository,
            operationService,
            auditRecorder,
            userService,
            teamService,
            teamLoader,
            subResourceLoader,
            deletedReader,
            backupReader,
            backupServiceProvider,
            provisionerProvider,
            DatabaseBackupProperties(),
            Clock.fixed(now, ZoneOffset.UTC),
        )

    init {
        every { repository.save(capture(saved)) } answers { firstArg() }
        every { backupServiceProvider.ifAvailable } returns backupService
        every { provisionerProvider.ifAvailable } returns mockk()
        every { operationService.register(OperationType.DATABASE_CREATE, any(), ADMIN) } answers {
            val target = secondArg<Database>()
            Operation(OPERATION_ID, OperationType.DATABASE_CREATE, "grn:${target.owner.id}:${target.id}", target.owner, ADMIN, now)
        }
        every { userService.findById(OWNER) } returns user(deletedAt = null)
    }

    @Test
    fun `원래 소유자가 있으면 그 앞으로 새 id의 creating DB를 만들고 db_create 작업을 돌려준다`() {
        val deleted = deletedDatabase(Owner.User(OWNER))

        val response = service.beginRecovery(actor, LoadedSubResource(deleted, backup()), null, null, ADMIN)

        val recovered = saved.captured
        assertNotEquals(deleted.id, recovered.id)
        assertEquals(Owner.User(OWNER), recovered.owner)
        assertEquals(deleted.name, recovered.name)
        assertEquals(DatabaseStatus.CREATING, recovered.status)
        assertEquals("grn:$OWNER:$DELETED_ID/$BACKUP_ID", recovered.recoveredFrom)
        assertEquals(now.plus(Duration.ofDays(14)), recovered.expiresAt)
        assertEquals("db.create", response.operation.type)
        assertEquals("grn:$OWNER:${recovered.id}", response.resource.grn)
        assertEquals("creating", response.resource.status)
    }

    @Test
    fun `사용 기간은 요청한 관리자가 아니라 소유자 기준이라 관리자 개인 소유면 31일이다`() {
        every { userService.findById(OWNER) } returns user(deletedAt = null, role = Role.ADMIN)

        service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup()), null, null, ADMIN)

        assertEquals(now.plus(Duration.ofDays(31)), saved.captured.expiresAt)
    }

    @Test
    fun `원래 소유자와 같은 owner를 보내면 보내지 않은 것과 같다`() {
        service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup()), null, OWNER, ADMIN)

        assertEquals(Owner.User(OWNER), saved.captured.owner)
    }

    @Test
    fun `감사 로그는 원래 GRN을 대상으로 operation과 백업과 되살린 GRN을 남긴다`() {
        val details = slot<Map<String, String>>()
        every {
            auditRecorder.record(actor, AuditEventType.DATABASE_DELETED_RECOVER, "grn:$OWNER:$DELETED_ID", capture(details))
        } returns Unit

        service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup()), null, null, ADMIN)

        assertEquals(OPERATION_ID, details.captured["operation_id"])
        assertEquals(BACKUP_ID, details.captured["backup_id"])
        assertEquals("grn:$OWNER:${saved.captured.id}", details.captured["recovered_grn"])
        assertEquals(null, details.captured["original_owner"])
    }

    @Test
    fun `삭제 뒤 보관 기간이 지났으면 404다`() {
        val deleted = deletedDatabase(Owner.User(OWNER), deletedAt = now.minus(Duration.ofDays(7)))

        val e =
            assertFailsWith<BusinessException> {
                service.beginRecovery(actor, LoadedSubResource(deleted, backup()), null, null, ADMIN)
            }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, e.errorCode)
        verify(exactly = 0) { repository.save(any()) }
    }

    @Test
    fun `원래 사용자가 탈퇴했는데 owner가 없으면 400 VALIDATION_FAILED다`() {
        every { userService.findById(OWNER) } returns user(deletedAt = now)

        val e =
            assertFailsWith<BusinessException> {
                service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup()), null, null, ADMIN)
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, e.errorCode)
    }

    @Test
    fun `원래 소유자가 있는데 다른 소유자를 보내면 400 VALIDATION_FAILED다`() {
        every { userService.findById(OTHER) } returns user(deletedAt = null)

        val e =
            assertFailsWith<BusinessException> {
                service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup()), null, OTHER, ADMIN)
            }

        assertEquals(ErrorCode.VALIDATION_FAILED, e.errorCode)
    }

    @Test
    fun `해체된 팀의 DB는 보낸 승인된 팀 앞으로 되살리고 감사 로그에 원래 소유자를 남긴다`() {
        every { teamLoader.load(actor, TEAM, Action.ADMIN_RECOVER_DATABASE, teamService) } returns team(TEAM, TeamStatus.DISSOLVED)
        val target = team(OTHER_TEAM, TeamStatus.APPROVED)
        val details = slot<Map<String, String>>()
        every { auditRecorder.record(actor, AuditEventType.DATABASE_DELETED_RECOVER, any(), capture(details)) } returns Unit

        service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.Team(TEAM)), backup()), target, null, ADMIN)

        assertEquals(Owner.Team(OTHER_TEAM), saved.captured.owner)
        assertEquals(now.plus(Duration.ofDays(31)), saved.captured.expiresAt)
        assertEquals(TEAM, details.captured["original_owner"])
        assertEquals(OTHER_TEAM, details.captured["owner"])
    }

    @Test
    fun `원래 팀이 없고 보낸 팀이 승인되지 않았으면 403 TEAM_NOT_APPROVED다`() {
        every {
            teamLoader.load(actor, TEAM, Action.ADMIN_RECOVER_DATABASE, teamService)
        } throws BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        val target = team(OTHER_TEAM, TeamStatus.PENDING)

        val e =
            assertFailsWith<BusinessException> {
                service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.Team(TEAM)), backup()), target, null, ADMIN)
            }

        assertEquals(ErrorCode.TEAM_NOT_APPROVED, e.errorCode)
    }

    @Test
    fun `원래 사용자가 탈퇴했고 보낸 사용자도 없으면 404다`() {
        every { userService.findById(OWNER) } returns user(deletedAt = now)
        every { userService.findById(OTHER) } returns null

        val e =
            assertFailsWith<BusinessException> {
                service.beginRecovery(actor, LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup()), null, OTHER, ADMIN)
            }

        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, e.errorCode)
    }

    @Test
    fun `되살리는 DB면 SYSTEM으로 삭제된 DB의 백업을 불러 새 DB에 넣는다`() {
        val recovered =
            Database.create(NEW_ID, "주문 DB", Owner.User(OWNER), DatabaseEngine.MYSQL, ADMIN, now, "grn:$OWNER:$DELETED_ID/$BACKUP_ID")
        val backup = backup()
        every {
            subResourceLoader.load(
                SystemActor,
                "grn:$OWNER:$DELETED_ID/$BACKUP_ID",
                Action.ADMIN_RECOVER_DATABASE,
                deletedReader,
                backupReader,
            )
        } returns LoadedSubResource(deletedDatabase(Owner.User(OWNER)), backup)

        service.fillFromBackup(recovered)

        verify { backupService.restore(backup, NEW_ID) }
    }

    @Test
    fun `일반 발급이면 백업을 넣지 않는다`() {
        val database = Database.create(NEW_ID, "주문 DB", Owner.User(OWNER), DatabaseEngine.MYSQL, OWNER, now)

        service.fillFromBackup(database)

        verify(exactly = 0) { backupService.restore(any(), any()) }
    }

    private fun deletedDatabase(
        owner: Owner,
        deletedAt: Instant = now.minus(Duration.ofDays(2)),
    ) = Database.create(DELETED_ID, "주문 DB", owner, DatabaseEngine.MYSQL, OWNER, now).apply {
        markActive()
        startDeleting()
        markDeleted(deletedAt)
    }

    private fun backup() =
        DatabaseBackup(BACKUP_ID, DELETED_ID, DatabaseBackupKind.DAILY, 1, "k.sql.gz", now.minus(Duration.ofDays(3)), now)

    private fun user(
        deletedAt: Instant?,
        role: Role = Role.USER,
    ) = mockk<User> {
        every { this@mockk.deletedAt } returns deletedAt
        every { this@mockk.role } returns role
    }

    private fun team(
        id: String,
        status: TeamStatus,
    ) = mockk<Team> {
        every { this@mockk.id } returns id
        every { this@mockk.status } returns status
        every { approved } returns (status == TeamStatus.APPROVED)
    }

    private companion object {
        const val ADMIN = "user-adm1n2b3c4d5"
        const val OWNER = "user-a1b2c3d4e5f6"
        const val OTHER = "user-z9y8x7w6v5t4"
        const val TEAM = "team-4p8w2k9m1xza"
        const val OTHER_TEAM = "team-7q2w3e4r5t6y"
        const val DELETED_ID = "db-k3m9x2p7q4ta"
        const val NEW_ID = "db-n5m6k7j8h9g0"
        const val BACKUP_ID = "backup-3x7q9m4k"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
    }
}
