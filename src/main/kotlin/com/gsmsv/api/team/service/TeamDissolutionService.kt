package com.gsmsv.api.team.service

import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.database.service.DatabaseResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.OwnedResource
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.ServiceResourceReader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.dto.TeamDissolutionPreviewResponse
import com.gsmsv.api.team.dto.TeamDissolutionRequestResponse
import com.gsmsv.api.team.dto.TeamDissolutionResourceResponse
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.vm.service.VmResourceReader
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class TeamDissolutionService(
    private val teamRepository: TeamRepository,
    private val resourceLoader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val databaseReader: DatabaseResourceReader,
    private val appReader: AppResourceReader,
    private val auditRecorder: AuditRecorder,
    private val notificationSender: NotificationSender,
) {
    @Transactional(readOnly = true)
    fun preview(
        actor: RequestActor,
        team: Team,
    ): TeamDissolutionPreviewResponse {
        val owner = Owner.Team(team.id)
        val resources =
            listOf(
                resources(actor, owner, vmReader) { it.name },
                resources(actor, owner, databaseReader) { it.name },
                resources(actor, owner, appReader) { it.name },
            ).flatten()
        return TeamDissolutionPreviewResponse(team.id, resources)
    }

    private fun <T : OwnedResource> resources(
        actor: RequestActor,
        owner: Owner,
        reader: ServiceResourceReader<T>,
        name: (T) -> String,
    ): List<TeamDissolutionResourceResponse> =
        resourceLoader.listVisible(actor, reader, owner).map { resource ->
            TeamDissolutionResourceResponse(
                grn = GrnParser.format(owner.id, resource.id),
                type = reader.type.prefix,
                name = name(resource),
            )
        }

    @Transactional
    fun request(
        actor: RequestActor,
        team: Team,
    ): TeamDissolutionRequestResponse {
        if (team.status == TeamStatus.DISSOLUTION_REQUESTED) {
            throw BusinessException(ErrorCode.CONFLICT)
        }
        team.requestDissolution()
        teamRepository.save(team)
        auditRecorder.record(actor, AuditEventType.TEAM_DISSOLUTION_REQUESTED, team.id)
        notificationSender.send(
            Owner.Team(team.id),
            NotificationMessage(
                NotificationCategory.TEAM_DISSOLUTION_REQUESTED,
                "팀 해체를 요청했습니다",
                "${team.name} 팀의 해체를 관리자에게 요청했습니다.",
            ),
        )
        return TeamDissolutionRequestResponse()
    }
}
