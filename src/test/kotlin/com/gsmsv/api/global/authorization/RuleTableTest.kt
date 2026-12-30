package com.gsmsv.api.global.authorization

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class RuleTableTest {
    private val memberActions =
        setOf(Action.VIEW, Action.VIEW_ACCESS_INFO, Action.EXTEND, Action.READ_BACKUP, Action.LEAVE_TEAM)
    private val leaderOnlyActions =
        setOf(
            Action.INVITE_MEMBER,
            Action.RESUBMIT_TEAM,
            Action.REMOVE_MEMBER,
            Action.GRANT_DEVOPS,
            Action.DISBAND_TEAM,
            Action.TRANSFER_LEADER,
            Action.REVOKE_DEVOPS,
        )
    private val adminOnlyActions =
        setOf(
            Action.APPROVE_TEAM,
            Action.APPROVE_DISBAND_TEAM,
            Action.ADMIN_TEAM_READ,
            Action.ADMIN_TEAM_APPROVE,
            Action.ADMIN_TEAM_REJECT,
            Action.VIEW_INFRA,
            Action.VIEW_AUDIT_LOG,
            Action.ADMIN_RECOVER_DATABASE,
            Action.EXPIRE_SUSPEND,
            Action.EXPIRE_DELETE,
        )

    @Test
    fun `팀원은 조회·접속 정보 보기·연장·백업 내려받기·탈퇴만 할 수 있다`() {
        assertEquals(memberActions, allowedActions(TeamRole.MEMBER))
    }

    @Test
    fun `DevOps는 팀장 전용·관리자 전용 동작을 뺀 모든 동작을 할 수 있다`() {
        assertEquals(Action.entries.toSet() - leaderOnlyActions - adminOnlyActions, allowedActions(TeamRole.DEVOPS))
    }

    @Test
    fun `DevOps는 대상이 본인일 때 DevOps 역할을 회수할 수 있다`() {
        assertEquals(
            Action.entries.toSet() - leaderOnlyActions - adminOnlyActions + Action.REVOKE_DEVOPS,
            allowedActions(TeamRole.DEVOPS, targetsSelf = true),
        )
    }

    @Test
    fun `일반 팀원은 대상이 본인이어도 DevOps 역할을 회수할 수 없다`() {
        // GitHub 연결을 끊는 동작(LEADER_OR_DEVOPS_OR_SELF)은 대상이 본인이면 역할과 상관없이 허용된다
        assertEquals(memberActions + Action.DISCONNECT_GITHUB_CONNECTION, allowedActions(TeamRole.MEMBER, targetsSelf = true))
    }

    @Test
    fun `팀장은 관리자 전용 동작을 뺀 모든 동작을 할 수 있다`() {
        assertEquals(Action.entries.toSet() - adminOnlyActions, allowedActions(TeamRole.LEADER))
    }

    @Test
    fun `GitHub 연결 끊기는 팀장·DevOps는 항상, 일반 팀원은 본인일 때만 할 수 있다`() {
        assertEquals(true, RuleTable.allows(TeamRole.LEADER, Action.DISCONNECT_GITHUB_CONNECTION))
        assertEquals(true, RuleTable.allows(TeamRole.DEVOPS, Action.DISCONNECT_GITHUB_CONNECTION))
        assertEquals(false, RuleTable.allows(TeamRole.MEMBER, Action.DISCONNECT_GITHUB_CONNECTION))
        assertEquals(true, RuleTable.allows(TeamRole.MEMBER, Action.DISCONNECT_GITHUB_CONNECTION, targetsSelf = true))
    }

    @Test
    fun `팀 승인 동작은 어떤 팀 역할로도 할 수 없다`() {
        for (role in TeamRole.entries) {
            assertEquals(emptySet(), adminOnlyActions.filter { RuleTable.allows(role, it, targetsSelf = true) }.toSet())
        }
    }

    private fun allowedActions(
        role: TeamRole,
        targetsSelf: Boolean = false,
    ): Set<Action> = Action.entries.filter { RuleTable.allows(role, it, targetsSelf) }.toSet()
}
