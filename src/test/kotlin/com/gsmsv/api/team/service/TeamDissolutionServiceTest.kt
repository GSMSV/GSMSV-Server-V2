package com.gsmsv.api.team.service

import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TeamDissolutionServiceTest {
    private val teamRepository = mockk<TeamRepository>()
    private val service =
        TeamDissolutionService(teamRepository, mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk())

    @Test
    fun `해체를 요청할 수 없는 상태의 팀은 conflict로 거절한다`() {
        listOf(
            TeamStatus.PENDING,
            TeamStatus.DISSOLUTION_REQUESTED,
            TeamStatus.DISSOLVING,
            TeamStatus.DISSOLVED,
        ).forEach { status ->
            val team = Team(TEAM_ID, "테스트 팀", status)
            every { teamRepository.findForUpdate(TEAM_ID) } returns team

            val exception = assertFailsWith<BusinessException> { service.request(UserActor(USER_ID), team) }

            assertEquals(ErrorCode.CONFLICT, exception.errorCode)
            assertEquals(status, team.status)
        }
        verify(exactly = 0) { teamRepository.save(any()) }
    }

    companion object {
        private const val TEAM_ID = "team-c3d4e5f6g7h8"
        private const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
