package com.gsmsv.api.team.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TeamTest {
    @Test
    fun `팀은 승인 대기 상태로 시작하고 승인되면 승인됨으로 바뀐다`() {
        val team = Team(TEAM_ID, "테스트 팀")

        assertEquals(TeamStatus.PENDING, team.status)
        assertFalse(team.approved)

        team.approve()

        assertEquals(TeamStatus.APPROVED, team.status)
        assertTrue(team.approved)
    }

    @Test
    fun `팀을 거절할 때 사유를 보관한다`() {
        val team = Team(TEAM_ID, "테스트 팀")

        team.reject("팀 이름을 확인해 주세요")

        assertEquals(TeamStatus.REJECTED, team.status)
        assertEquals("팀 이름을 확인해 주세요", team.rejectionReason)
        assertFalse(team.approved)
    }

    @Test
    fun `빈 거절 사유는 받지 않는다`() {
        val team = Team(TEAM_ID, "테스트 팀")

        assertFailsWith<IllegalArgumentException> { team.reject(" ") }
    }

    @Test
    fun `거절된 팀을 이름을 바꿔 다시 신청하고 거절 사유를 보존한다`() {
        val team = Team(TEAM_ID, "기존 팀")
        team.reject("이름 확인 필요")

        team.resubmit("새 팀")

        assertEquals(TeamStatus.PENDING, team.status)
        assertEquals("새 팀", team.name)
        assertEquals("이름 확인 필요", team.rejectionReason)
    }

    @Test
    fun `팀 해체 요청은 상태를 변경하고 중복 요청은 거부한다`() {
        val team = Team(TEAM_ID, "테스트 팀", TeamStatus.APPROVED)

        team.requestDissolution()

        assertEquals(TeamStatus.DISSOLUTION_REQUESTED, team.status)
        assertFailsWith<IllegalStateException> { team.requestDissolution() }
    }

    @Test
    fun `거절된 팀은 해체를 요청할 수 있다`() {
        val team = Team(TEAM_ID, "테스트 팀", TeamStatus.REJECTED, "사유")

        team.requestDissolution()

        assertEquals(TeamStatus.DISSOLUTION_REQUESTED, team.status)
    }

    @Test
    fun `승인도 거절도 아닌 팀 상태에서는 해체 요청을 거부한다`() {
        listOf(
            TeamStatus.PENDING,
            TeamStatus.DISSOLUTION_REQUESTED,
            TeamStatus.DISSOLVING,
            TeamStatus.DISSOLVED,
        ).forEach { status ->
            val team = Team(TEAM_ID, "테스트 팀", status)

            assertFailsWith<IllegalStateException> { team.requestDissolution() }
            assertEquals(status, team.status)
        }
    }

    companion object {
        private const val TEAM_ID = "team-c3d4e5f6g7h8"
    }
}
