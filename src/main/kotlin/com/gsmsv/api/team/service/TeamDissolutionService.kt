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
import com.gsmsv.api.operation.dto.OperationRefResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamDissolutionChild
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.dto.TeamDissolutionAcceptedResource
import com.gsmsv.api.team.dto.TeamDissolutionAcceptedResponse
import com.gsmsv.api.team.dto.TeamDissolutionPreviewResponse
import com.gsmsv.api.team.dto.TeamDissolutionRequestResponse
import com.gsmsv.api.team.dto.TeamDissolutionResourceResponse
import com.gsmsv.api.team.repository.TeamDissolutionChildRepository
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
    private val operationService: OperationService,
    private val childRepository: TeamDissolutionChildRepository,
) {
    @Transactional(readOnly = true)
    fun preview(
        actor: RequestActor,
        team: Team,
    ): TeamDissolutionPreviewResponse {
        val owner = Owner.Team(team.id)
        return TeamDissolutionPreviewResponse(
            team.id,
            targets(actor, owner).map { target ->
                TeamDissolutionResourceResponse(GrnParser.format(owner.id, target.id), target.type, target.name)
            },
        )
    }

    private fun targets(
        actor: RequestActor,
        owner: Owner,
    ): List<ResourceTarget> =
        listOf(
            targets(actor, owner, vmReader) { it.name },
            targets(actor, owner, databaseReader) { it.name },
            targets(actor, owner, appReader) { it.name },
        ).flatten()

    private fun <T : OwnedResource> targets(
        actor: RequestActor,
        owner: Owner,
        reader: ServiceResourceReader<T>,
        name: (T) -> String,
    ): List<ResourceTarget> =
        resourceLoader.listVisible(actor, reader, owner).map {
            ResourceTarget(reader.type.prefix, it.id, name(it))
        }

    @Transactional
    fun request(
        actor: RequestActor,
        team: Team,
    ): TeamDissolutionRequestResponse {
        val lockedTeam = teamRepository.findForUpdate(team.id) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (lockedTeam.status == TeamStatus.DISSOLUTION_REQUESTED) throw BusinessException(ErrorCode.CONFLICT)
        lockedTeam.requestDissolution()
        teamRepository.save(lockedTeam)
        auditRecorder.record(actor, AuditEventType.TEAM_DISSOLUTION_REQUESTED, lockedTeam.id)
        notificationSender.send(
            Owner.Team(lockedTeam.id),
            NotificationMessage(
                NotificationCategory.TEAM_DISSOLUTION_REQUESTED,
                "팀 해체를 요청했습니다",
                "${lockedTeam.name} 팀의 해체를 관리자에게 요청했습니다.",
            ),
        )
        return TeamDissolutionRequestResponse()
    }

    @Transactional
    fun approve(
        actor: RequestActor,
        teamId: String,
    ): TeamDissolutionAcceptedResponse {
        val team = teamRepository.findForUpdate(teamId) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (team.status != TeamStatus.DISSOLUTION_REQUESTED) throw BusinessException(ErrorCode.CONFLICT)
        val resources = targets(actor, Owner.Team(team.id))
        team.startDissolution()
        teamRepository.saveAndFlush(team)
        val operation = operationService.registerTeamDissolution(team.id, actor.userId)
        childRepository.saveAll(
            resources.map {
                TeamDissolutionChild("${operation.id}:${it.id}", operation.id, it.type, it.id)
            },
        )
        auditRecorder.record(actor, AuditEventType.TEAM_DISSOLUTION_APPROVED, team.id, mapOf("operation_id" to operation.id))
        notificationSender.send(
            Owner.Team(team.id),
            NotificationMessage(
                NotificationCategory.TEAM_DISSOLUTION_APPROVED,
                "팀 해체를 승인했습니다",
                "${team.name} 팀의 해체 작업을 시작했습니다.",
            ),
        )
        return TeamDissolutionAcceptedResponse(OperationRefResponse.from(operation), TeamDissolutionAcceptedResource(team.id))
    }

    private data class ResourceTarget(
        val type: String,
        val id: String,
        val name: String,
    )
}
