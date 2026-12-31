package com.gsmsv.api.team

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.authorization.TeamLoader
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamInvitation
import com.gsmsv.api.team.domain.TeamMember
import com.gsmsv.api.team.repository.TeamInvitationRepository
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.team.service.TeamService
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class TeamPersistenceTest
    @Autowired
    constructor(
        private val teamRepository: TeamRepository,
        private val teamMemberRepository: TeamMemberRepository,
        private val invitationRepository: TeamInvitationRepository,
        private val teamService: TeamService,
        private val teamLoader: TeamLoader,
    ) {
        @Test
        fun `팀과 멤버십을 저장하고 권한 로더에 연결한다`() {
            val teamId = IdGenerator.teamId()
            val userId = "user-a1b2c3d4e5f6"
            teamRepository.saveAndFlush(Team(teamId, "통합 테스트 팀"))
            teamMemberRepository.saveAndFlush(TeamMember(IdGenerator.teamMemberId(), teamId, userId, TeamRole.LEADER))

            val team = teamService.findById(teamId)

            assertNotNull(team)
            assertEquals(teamId, team.id)
            assertTrue(team.approved.not())
            assertEquals(TeamRole.LEADER, teamService.findRole(teamId, userId))
            assertEquals(mapOf(teamId to TeamRole.LEADER), teamService.findMemberships(userId).filterKeys { it == teamId })
            assertNotNull(teamLoader)
        }

        @Test
        fun `한 팀에는 팀장이 한 명만 저장된다`() {
            val teamId = IdGenerator.teamId()
            teamRepository.saveAndFlush(Team(teamId, "팀장 중복 테스트 팀"))
            teamMemberRepository.saveAndFlush(TeamMember(IdGenerator.teamMemberId(), teamId, USER_ID, TeamRole.LEADER))

            assertFailsWith<DataIntegrityViolationException> {
                teamMemberRepository.saveAndFlush(
                    TeamMember(IdGenerator.teamMemberId(), teamId, OTHER_USER_ID, TeamRole.LEADER),
                )
            }
        }

        @Test
        fun `기존 팀원을 팀장으로 바꿔도 팀장이 두 명이면 DB가 막는다`() {
            val teamId = IdGenerator.teamId()
            teamRepository.saveAndFlush(Team(teamId, "팀장 역할 변경 테스트 팀"))
            teamMemberRepository.saveAndFlush(TeamMember(IdGenerator.teamMemberId(), teamId, USER_ID, TeamRole.LEADER))
            val member = TeamMember(IdGenerator.teamMemberId(), teamId, OTHER_USER_ID, TeamRole.MEMBER)
            teamMemberRepository.saveAndFlush(member)

            member.changeRole(TeamRole.LEADER)

            assertFailsWith<DataIntegrityViolationException> {
                teamMemberRepository.saveAndFlush(member)
            }
        }

        @Test
        fun `한 사용자는 같은 팀에 중복 등록할 수 없다`() {
            val teamId = IdGenerator.teamId()
            teamRepository.saveAndFlush(Team(teamId, "멤버 중복 테스트 팀"))
            teamMemberRepository.saveAndFlush(TeamMember(IdGenerator.teamMemberId(), teamId, USER_ID, TeamRole.LEADER))

            assertFailsWith<DataIntegrityViolationException> {
                teamMemberRepository.saveAndFlush(
                    TeamMember(IdGenerator.teamMemberId(), teamId, USER_ID, TeamRole.MEMBER),
                )
            }
        }

        @Test
        fun `내 팀 목록은 커서가 없으면 첫 장부터 최신 순으로 주고 커서 뒤로 이어진다`() {
            val older = Team(IdGenerator.teamId(), "먼저 만든 팀", initialCreatedAt = Instant.parse("2026-12-01T00:00:01Z"))
            val newer = Team(IdGenerator.teamId(), "나중에 만든 팀", initialCreatedAt = Instant.parse("2026-12-01T00:00:02Z"))
            teamRepository.saveAllAndFlush(listOf(older, newer))
            val teamIds = listOf(older.id, newer.id)

            val first = teamRepository.findPageByIds(teamIds, null, null, PageRequest.of(0, 20))
            val next = teamRepository.findPageByIds(teamIds, newer.createdAt, newer.id, PageRequest.of(0, 20))

            assertEquals(listOf(newer.id, older.id), first.map(Team::id))
            assertEquals(listOf(older.id), next.map(Team::id))
        }

        @Test
        fun `초대 목록은 커서가 없으면 첫 장부터 최신 순으로 주고 커서 뒤로 이어진다`() {
            val teamId = IdGenerator.teamId()
            teamRepository.saveAndFlush(Team(teamId, "초대 목록 테스트 팀"))
            val older = invitation(teamId, "a", "2026-12-01T00:00:01Z")
            val newer = invitation(teamId, "b", "2026-12-01T00:00:02Z")
            invitationRepository.saveAllAndFlush(listOf(older, newer))
            val now = Instant.parse("2026-12-02T00:00:00Z")

            val first = invitationRepository.findActivePage(teamId, now, null, null, PageRequest.of(0, 20))
            val next = invitationRepository.findActivePage(teamId, now, newer.sentAt, newer.id, PageRequest.of(0, 20))

            assertEquals(listOf(newer.id, older.id), first.map { it.id })
            assertEquals(listOf(older.id), next.map { it.id })
        }

        private fun invitation(
            teamId: String,
            key: String,
            sentAt: String,
        ) = TeamInvitation(
            id = IdGenerator.invitationId(),
            teamId = teamId,
            email = "$key@example.com",
            initialTokenHash = key.repeat(64),
            initialSentAt = Instant.parse(sentAt),
            initialExpiresAt = Instant.parse("2026-12-08T00:00:00Z"),
        )

        companion object {
            private const val USER_ID = "user-a1b2c3d4e5f6"
            private const val OTHER_USER_ID = "user-b2c3d4e5f6g7"
        }
    }
