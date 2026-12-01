package com.gsmsv.api.team.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationError
import com.gsmsv.api.operation.domain.OperationStage
import com.gsmsv.api.operation.domain.OperationStatus
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.repository.OperationRepository
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamDissolutionChild
import com.gsmsv.api.team.domain.TeamMember
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamDissolutionChildRepository
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Instant
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals

class TeamDissolutionProcessorTest {
    private val operationRepository = mockk<OperationRepository>()
    private val childRepository = mockk<TeamDissolutionChildRepository>(relaxed = true)
    private val teamRepository = mockk<TeamRepository>()
    private val memberRepository = mockk<TeamMemberRepository>()
    private val starter = mockk<TeamDissolutionChildStarter>()
    private val operationService = mockk<OperationService>(relaxed = true)
    private val processor =
        TeamDissolutionProcessor(
            operationRepository,
            childRepository,
            teamRepository,
            memberRepository,
            starter,
            operationService,
        )

    @Test
    fun `모든 하위 작업이 성공하면 팀과 상위 작업을 완료하고 멤버를 삭제한다`() {
        val parent = operation("op-parent-1234", null)
        val childOperation =
            operation("op-child-1234", null).apply {
                report(OperationStatus.SUCCEEDED, OperationStage.RUNNING, 0, null, Instant.now())
            }
        val child = TeamDissolutionChild("op-parent-1234:vm-a1234567", parent.id, "vm", "vm-a1234567")
        val team = Team(TEAM_ID, "test", TeamStatus.DISSOLVING)
        mockBase(parent, team, child)
        every { childRepository.save(child) } returns child
        every { starter.start(TEAM_ID, parent.createdBy, child) } returns childOperation.id
        every { operationRepository.findById(childOperation.id) } returns Optional.of(childOperation)
        every { memberRepository.findAllByTeamId(TEAM_ID) } returns emptyList()
        every { memberRepository.deleteAll(emptyList()) } returns Unit
        every { operationService.finishWithoutJob(parent.id, any()) } answers {
            val error = secondArg<OperationError?>()
            parent.report(
                if (error == null) OperationStatus.SUCCEEDED else OperationStatus.FAILED,
                OperationStage.RUNNING,
                0,
                error,
                Instant.now(),
            )
        }

        processor.process(parent.id)

        assertEquals(TeamStatus.DISSOLVED, team.status)
        verify { memberRepository.deleteAll(emptyList()) }
        verify { operationService.startWithoutJob(parent.id) }
        verify { operationService.finishWithoutJob(parent.id, null) }

        processor.process(parent.id)

        verify(exactly = 1) { starter.start(TEAM_ID, parent.createdBy, child) }
    }

    @Test
    fun `하위 작업 시작 실패면 팀은 해체 중에 남고 상위 작업은 실패한다`() {
        val parent = operation("op-parent-1234", null)
        val child = TeamDissolutionChild("op-parent-1234:vm-a1234567", parent.id, "vm", "vm-a1234567")
        val team = Team(TEAM_ID, "test", TeamStatus.DISSOLVING)
        mockBase(parent, team, child)
        every { childRepository.save(child) } returns child
        every { starter.start(TEAM_ID, parent.createdBy, child) } throws IllegalStateException("start failed")

        processor.process(parent.id)

        assertEquals(TeamStatus.DISSOLVING, team.status)
        assertEquals(true, child.initiationFailed)
        verify { operationService.finishWithoutJob(parent.id, any()) }
        verify(exactly = 0) { memberRepository.deleteAll(any<List<TeamMember>>()) }
    }

    @Test
    fun `하위 operation 실패면 팀을 유지하고 상위 작업을 실패 처리한다`() {
        val parent = operation("op-parent-1234", null)
        val childOperation =
            operation("op-child-1234", null).apply {
                report(
                    OperationStatus.FAILED,
                    OperationStage.RUNNING,
                    0,
                    OperationError("OPERATION_FAILED", "failed", false),
                    Instant.now(),
                )
            }
        val child =
            TeamDissolutionChild(
                "op-parent-1234:vm-a1234567",
                parent.id,
                "vm",
                "vm-a1234567",
                childOperation.id,
            )
        val team = Team(TEAM_ID, "test", TeamStatus.DISSOLVING)
        mockBase(parent, team, child)
        every { operationRepository.findById(childOperation.id) } returns Optional.of(childOperation)

        processor.process(parent.id)

        assertEquals(TeamStatus.DISSOLVING, team.status)
        verify { operationService.finishWithoutJob(parent.id, any()) }
        verify(exactly = 0) { memberRepository.deleteAll(any<List<TeamMember>>()) }
    }

    @Test
    fun `하위 operation 레코드가 사라지면 상위 작업을 실패 처리한다`() {
        val parent = operation("op-parent-1234", null)
        val child =
            TeamDissolutionChild(
                "op-parent-1234:vm-a1234567",
                parent.id,
                "vm",
                "vm-a1234567",
                "op-child-1234",
            )
        val team = Team(TEAM_ID, "test", TeamStatus.DISSOLVING)
        mockBase(parent, team, child)
        every { operationRepository.findById(child.childOperationId!!) } returns Optional.empty()

        processor.process(parent.id)

        assertEquals(TeamStatus.DISSOLVING, team.status)
        verify { operationService.finishWithoutJob(parent.id, any()) }
        verify(exactly = 0) { memberRepository.deleteAll(any<List<TeamMember>>()) }
    }

    private fun mockBase(
        parent: Operation,
        team: Team,
        child: TeamDissolutionChild,
    ) {
        every { operationRepository.findById(parent.id) } returns Optional.of(parent)
        every { teamRepository.findForUpdate(TEAM_ID) } returns team
        every { teamRepository.save(team) } returns team
        every { childRepository.findAllByParentOperationId(parent.id) } returns listOf(child)
    }

    private fun operation(
        id: String,
        targetGrn: String?,
    ) = Operation(id, OperationType.TEAM_DISSOLVE, targetGrn, Owner.Team(TEAM_ID), ADMIN_ID, Instant.now(), TEAM_ID)

    private companion object {
        const val TEAM_ID = "team-c3d4e5f6g7h8"
        const val ADMIN_ID = "user-a1b2c3d4e5f6"
    }
}
