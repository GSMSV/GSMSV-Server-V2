package com.gsmsv.api.database.controller

import com.gsmsv.api.database.dto.DatabaseOperationResource
import com.gsmsv.api.database.dto.RestoreDeletedDatabaseRequest
import com.gsmsv.api.database.service.DatabaseBackupResourceReader
import com.gsmsv.api.database.service.DeletedDatabaseRecoveryService
import com.gsmsv.api.database.service.DeletedDatabaseResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.RequirePermission
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.grn.Grn
import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.IdPattern
import com.gsmsv.api.global.idempotency.Idempotent
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.CurrentUser
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.team.service.TeamService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v2/admin/deleted-databases")
class AdminDatabaseController(
    private val subResourceLoader: SubResourceLoader,
    private val teamLoader: TeamLoader,
    private val deletedReader: DeletedDatabaseResourceReader,
    private val backupReader: DatabaseBackupResourceReader,
    private val teamService: TeamService,
    private val recoveryService: DeletedDatabaseRecoveryService,
) {
    /**
     * 11.12 삭제된 DB 백업 되살리기. 관리자만 한다. 경로는 삭제된 DB의 원래 GRN이고, 삭제된 행 전용 조회로 같은 로더를 지난다.
     * `backup_file`이 그 DB의 백업이 아니면 로더가 404를 낸다. 새 id로 만들므로 같은 요청을 두 번 받지 않도록 멱등 키를 받는다.
     */
    @RequirePermission(Action.ADMIN_RECOVER_DATABASE)
    @Idempotent
    @PostMapping("/{grn}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun restore(
        @CurrentUser user: AuthenticatedUser,
        @PathVariable grn: Grn,
        @Valid @RequestBody request: RestoreDeletedDatabaseRequest,
    ): OperationAcceptedResponse<DatabaseOperationResource> {
        val actor = user.toActor()
        val loaded =
            subResourceLoader.load(actor, grn.value, request.backupFile, Action.ADMIN_RECOVER_DATABASE, deletedReader, backupReader)
        val owner = request.owner
        // owner는 id다. 팀이면 팀 로더로 꺼내고, 아니면 사용자 id 형식을 검사한다 (둘 다 아니면 400 INVALID_RESOURCE_ID)
        val targetTeam =
            owner
                ?.takeIf { it.startsWith(TEAM_PREFIX) }
                ?.let { teamLoader.load(actor, it, Action.ADMIN_RECOVER_DATABASE, teamService) }
        val targetUserId = owner?.takeIf { targetTeam == null }?.let { IdParser.requireUserId(it) }
        return recoveryService.beginRecovery(actor, loaded, targetTeam, targetUserId, user.userId)
    }

    private companion object {
        const val TEAM_PREFIX = "${IdPattern.TEAM_PREFIX}-"
    }
}
