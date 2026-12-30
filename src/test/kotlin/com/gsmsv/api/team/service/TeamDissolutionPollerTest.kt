package com.gsmsv.api.team.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.repository.OperationRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifySequence
import org.junit.jupiter.api.Test
import java.time.Instant

class TeamDissolutionPollerTest {
    private val processor = mockk<TeamDissolutionProcessor>(relaxed = true)
    private val operationRepository = mockk<OperationRepository>()
    private val poller = TeamDissolutionPoller(processor, operationRepository)

    @Test
    fun `한 operation 처리 예외가 다음 operation 처리를 막지 않는다`() {
        every { operationRepository.findAllByTypeAndFinishedAtIsNull(OperationType.TEAM_DISSOLVE) } returns
            listOf(operation("op-parent-1234"), operation("op-parent-5678"))
        every { processor.process("op-parent-1234") } throws IllegalStateException("failed")

        poller.poll()

        verifySequence {
            processor.process("op-parent-1234")
            processor.process("op-parent-5678")
        }
    }

    private fun operation(id: String) =
        Operation(id, OperationType.TEAM_DISSOLVE, null, Owner.Team(TEAM_ID), ADMIN_ID, Instant.now(), TEAM_ID)

    private companion object {
        const val TEAM_ID = "team-c3d4e5f6g7h8"
        const val ADMIN_ID = "user-a1b2c3d4e5f6"
    }
}
