package com.gsmsv.api.team.service

import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.repository.OperationRepository
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamDissolutionChildRepository
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val dissolutionLog = KotlinLogging.logger {}

@Component
class TeamDissolutionPoller(
    private val processor: TeamDissolutionProcessor,
    private val operationRepository: OperationRepository,
) {
    @Scheduled(fixedDelayString = "PT5S")
    fun poll() {
        operationRepository.findAllByTypeAndFinishedAtIsNull(OperationType.TEAM_DISSOLVE).forEach {
            try {
                processor.process(it.id)
            } catch (exception: Exception) {
                dissolutionLog.error(exception) { "팀 해체 operation 처리 실패: ${it.id}" }
            }
        }
    }
}

@Service
class TeamDissolutionProcessor(
    private val operationRepository: OperationRepository,
    private val childRepository: TeamDissolutionChildRepository,
    private val teamRepository: TeamRepository,
    private val memberRepository: TeamMemberRepository,
    private val starter: TeamDissolutionChildStarter,
    private val operationService: OperationService,
) {
    @Transactional
    fun process(operationId: String) {
        val operation = operationRepository.findById(operationId).orElse(null) ?: return
        val teamId = operation.targetId ?: return
        val team = teamRepository.findForUpdate(teamId) ?: return
        if (team.status != TeamStatus.DISSOLVING) return
        operationService.startWithoutJob(operationId)
        val children = childRepository.findAllByParentOperationId(operationId)
        children.filter { it.childOperationId == null && !it.initiationFailed }.forEach { child ->
            try {
                child.started(starter.start(teamId, operation.createdBy, child))
            } catch (exception: Exception) {
                child.failedToStart()
                dissolutionLog.error(exception) { "팀 해체 하위 작업 시작 실패: ${child.resourceType}" }
            }
            childRepository.save(child)
        }
        val latestChildren = childRepository.findAllByParentOperationId(operationId)
        if (latestChildren.any { it.initiationFailed }) {
            operationService.finishWithoutJob(operationId, FAILED_ERROR)
            return
        }
        val childOperations =
            latestChildren.mapNotNull { child ->
                child.childOperationId?.let { operationRepository.findById(it).orElse(null) }
            }
        if (childOperations.size != latestChildren.size) {
            operationService.finishWithoutJob(operationId, FAILED_ERROR)
            return
        }
        if (childOperations.any { it.finishedAt == null }) return
        if (childOperations.any { it.status.name != "SUCCEEDED" }) {
            operationService.finishWithoutJob(operationId, FAILED_ERROR)
            return
        }
        team.completeDissolution()
        teamRepository.save(team)
        memberRepository.deleteAll(memberRepository.findAllByTeamId(teamId))
        operationService.finishWithoutJob(operationId, null)
    }

    private companion object {
        val FAILED_ERROR = OperationError("OPERATION_FAILED", "팀 해체 작업을 완료하지 못했습니다.", retryable = false)
    }
}
