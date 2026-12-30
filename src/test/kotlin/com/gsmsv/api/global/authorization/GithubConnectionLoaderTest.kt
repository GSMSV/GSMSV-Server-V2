package com.gsmsv.api.global.authorization

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertSame

class GithubConnectionLoaderTest {
    private val teamConnection = FakeConnection("ghc-7w8k9q0p1a2s", Owner.Team(TEAM), connectedByUserId = ME)
    private val myConnection = FakeConnection("ghc-8x9k2q3p4a5s", Owner.User(ME))
    private val otherUserConnection = FakeConnection("ghc-9y2k3q4p5a6s", Owner.User(OTHER_USER))
    private val reader = FakeGithubConnectionReader(teamConnection, myConnection, otherUserConnection)

    private val auditLogger = mockk<AuthorizationAuditLogger>(relaxed = true)

    private fun loader(vararg memberships: Pair<String, Map<String, TeamRole>>) =
        GithubConnectionLoader(AuthorizationPolicy(FakeTeamMembershipReader(memberships.toMap())), auditLogger)

    private fun errorOf(block: () -> Unit): ErrorCode = assertThrows<BusinessException> { block() }.errorCode

    @Test
    fun `팀 연결은 조회 동작이면 팀원 전원이 볼 수 있다`() {
        for (role in TeamRole.entries) {
            val loaded = loader(TEAM to mapOf(ME to role)).load(UserActor(ME), teamConnection.id, Action.VIEW, reader)

            assertSame(teamConnection, loaded, "$role")
        }
    }

    @Test
    fun `팀 연결의 팀원이 아니면 404다`() {
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, errorOf { loader().load(UserActor(ME), teamConnection.id, Action.VIEW, reader) })
    }

    @Test
    fun `일반 팀원은 연결 관리 동작을 할 수 없고 팀장·DevOps는 할 수 있다`() {
        assertEquals(
            ErrorCode.ACCESS_DENIED,
            errorOf {
                loader(TEAM to mapOf(ME to TeamRole.MEMBER)).load(UserActor(ME), teamConnection.id, Action.MANAGE_GITHUB_CONNECTION, reader)
            },
        )
        assertSame(
            teamConnection,
            loader(TEAM to mapOf(ME to TeamRole.DEVOPS)).load(UserActor(ME), teamConnection.id, Action.MANAGE_GITHUB_CONNECTION, reader),
        )
    }

    @Test
    fun `일반 팀원도 자기가 연결한 연결은 끊을 수 있다`() {
        assertSame(
            teamConnection,
            loader(
                TEAM to mapOf(ME to TeamRole.MEMBER),
            ).load(UserActor(ME), teamConnection.id, Action.DISCONNECT_GITHUB_CONNECTION, reader),
        )
    }

    @Test
    fun `다른 사람이 연결한 연결은 일반 팀원이 끊을 수 없다`() {
        val otherConnectorConnection = FakeConnection("ghc-2a3b4c5d6e7f", Owner.Team(TEAM), connectedByUserId = OTHER_USER)
        val readerWithOther = FakeGithubConnectionReader(otherConnectorConnection)

        assertEquals(
            ErrorCode.ACCESS_DENIED,
            errorOf {
                loader(TEAM to mapOf(ME to TeamRole.MEMBER)).load(
                    UserActor(ME),
                    otherConnectorConnection.id,
                    Action.DISCONNECT_GITHUB_CONNECTION,
                    readerWithOther,
                )
            },
        )
    }

    @Test
    fun `내 개인 연결은 볼 수 있고 남의 개인 연결은 404다`() {
        assertSame(myConnection, loader().load(UserActor(ME), myConnection.id, Action.VIEW, reader))
        assertEquals(ErrorCode.RESOURCE_NOT_FOUND, errorOf { loader().load(UserActor(ME), otherUserConnection.id, Action.VIEW, reader) })
    }

    @Test
    fun `id 형식이 틀리면 DB를 보기 전에 400으로 거절한다`() {
        assertEquals(ErrorCode.INVALID_RESOURCE_ID, errorOf { loader().load(UserActor(ME), "op-7w8k9q0p1a2s", Action.VIEW, reader) })
        assertEquals(0, reader.findByIdCount)
    }

    @Test
    fun `관리자는 통과하고 감사 로그를 남긴다`() {
        val actor = AdminActor(ME)

        assertSame(teamConnection, loader().load(actor, teamConnection.id, Action.VIEW, reader))

        verify { auditLogger.record(actor, Action.VIEW, teamConnection.id, Decision.AllowAsAdmin) }
    }

    private class FakeConnection(
        override val id: String,
        override val owner: Owner,
        override val connectedByUserId: String = "user-c3d4e5f6g7h8",
    ) : GithubConnectionRecord

    private class FakeGithubConnectionReader(
        vararg connections: FakeConnection,
    ) : GithubConnectionReader<FakeConnection> {
        private val connections = connections.toList()
        var findByIdCount = 0
            private set

        override fun findById(id: String): FakeConnection? {
            findByIdCount++
            return connections.find { it.id == id }
        }
    }
}
