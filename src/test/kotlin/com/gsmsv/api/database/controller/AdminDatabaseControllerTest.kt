package com.gsmsv.api.database.controller

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseBackup
import com.gsmsv.api.database.dto.DatabaseOperationResource
import com.gsmsv.api.database.service.DatabaseBackupResourceReader
import com.gsmsv.api.database.service.DeletedDatabaseRecoveryService
import com.gsmsv.api.database.service.DeletedDatabaseResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.LoadedSubResource
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.dto.OperationRefResponse
import com.gsmsv.api.support.ApiWebMvcTest
import com.gsmsv.api.support.TestTokens
import com.gsmsv.api.support.bearer
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.service.TeamService
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post

@ApiWebMvcTest(AdminDatabaseController::class)
class AdminDatabaseControllerTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val tokens: TestTokens,
) {
    @MockkBean
    private lateinit var subResourceLoader: SubResourceLoader

    @MockkBean
    private lateinit var teamLoader: TeamLoader

    @MockkBean
    private lateinit var deletedReader: DeletedDatabaseResourceReader

    @MockkBean
    private lateinit var backupReader: DatabaseBackupResourceReader

    @MockkBean
    private lateinit var teamService: TeamService

    @MockkBean
    private lateinit var recoveryService: DeletedDatabaseRecoveryService

    private val loaded = LoadedSubResource(mockk<Database>(), mockk<DatabaseBackup>())

    @Test
    fun `관리자가 원래 GRN과 백업으로 요청하면 202와 db_create 작업을 돌려준다`() {
        val actor = AdminActor(ADMIN)
        every {
            subResourceLoader.load(actor, GRN, BACKUP_ID, Action.ADMIN_RECOVER_DATABASE, deletedReader, backupReader)
        } returns loaded
        every { recoveryService.beginRecovery(actor, loaded, null, null, ADMIN) } returns accepted()

        mockMvc
            .post("/api/v2/admin/deleted-databases/$GRN/restore") {
                bearer(tokens.admin(ADMIN))
                contentType = MediaType.APPLICATION_JSON
                content = """{"backup_file":"$BACKUP_ID"}"""
            }.andExpect {
                status { isAccepted() }
                jsonPath("$.operation.type") { value("db.create") }
                jsonPath("$.resource.grn") { value(NEW_GRN) }
                jsonPath("$.resource.status") { value("creating") }
            }
    }

    @Test
    fun `owner가 팀이면 팀 로더로 꺼내 서비스에 넘긴다`() {
        val actor = AdminActor(ADMIN)
        val team = mockk<Team>()
        every {
            subResourceLoader.load(actor, GRN, BACKUP_ID, Action.ADMIN_RECOVER_DATABASE, deletedReader, backupReader)
        } returns loaded
        every { teamLoader.load(actor, TEAM, Action.ADMIN_RECOVER_DATABASE, teamService) } returns team
        every { recoveryService.beginRecovery(actor, loaded, team, null, ADMIN) } returns accepted()

        mockMvc
            .post("/api/v2/admin/deleted-databases/$GRN/restore") {
                bearer(tokens.admin(ADMIN))
                contentType = MediaType.APPLICATION_JSON
                content = """{"backup_file":"$BACKUP_ID","owner":"$TEAM"}"""
            }.andExpect { status { isAccepted() } }

        verify { recoveryService.beginRecovery(actor, loaded, team, null, ADMIN) }
    }

    @Test
    fun `owner가 사용자 id 형식도 팀 id 형식도 아니면 400 INVALID_RESOURCE_ID다`() {
        val actor = AdminActor(ADMIN)
        every {
            subResourceLoader.load(actor, GRN, BACKUP_ID, Action.ADMIN_RECOVER_DATABASE, deletedReader, backupReader)
        } returns loaded

        mockMvc
            .post("/api/v2/admin/deleted-databases/$GRN/restore") {
                bearer(tokens.admin(ADMIN))
                contentType = MediaType.APPLICATION_JSON
                content = """{"backup_file":"$BACKUP_ID","owner":"nobody"}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_RESOURCE_ID") }
            }
    }

    @Test
    fun `backup_file이 비어 있으면 400 VALIDATION_FAILED다`() {
        mockMvc
            .post("/api/v2/admin/deleted-databases/$GRN/restore") {
                bearer(tokens.admin(ADMIN))
                contentType = MediaType.APPLICATION_JSON
                content = """{"backup_file":" "}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_FAILED") }
            }
    }

    @Test
    fun `관리자가 아니면 로더가 거절한 대로 403이다`() {
        every {
            subResourceLoader.load(UserActor(ADMIN), GRN, BACKUP_ID, Action.ADMIN_RECOVER_DATABASE, deletedReader, backupReader)
        } throws BusinessException(ErrorCode.ACCESS_DENIED)

        mockMvc
            .post("/api/v2/admin/deleted-databases/$GRN/restore") {
                bearer(tokens.user(ADMIN))
                contentType = MediaType.APPLICATION_JSON
                content = """{"backup_file":"$BACKUP_ID"}"""
            }.andExpect { status { isForbidden() } }
    }

    private fun accepted() =
        OperationAcceptedResponse(
            OperationRefResponse(OPERATION_ID, "db.create", "queued", "queued"),
            DatabaseOperationResource(NEW_GRN, "creating"),
        )

    private companion object {
        const val ADMIN = "user-adm1n2b3c4d5"
        const val GRN = "grn:user-a1b2c3d4e5f6:db-k3m9x2p7q4ta"
        const val NEW_GRN = "grn:user-a1b2c3d4e5f6:db-n5m6k7j8h9g0"
        const val TEAM = "team-4p8w2k9m1xza"
        const val BACKUP_ID = "backup-3x7q9m4k"
        const val OPERATION_ID = "op-7w8k9q0p1a2s"
    }
}
