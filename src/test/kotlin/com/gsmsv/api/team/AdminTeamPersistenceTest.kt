package com.gsmsv.api.team

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageRequest
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class AdminTeamPersistenceTest
    @Autowired
    constructor(
        private val teamRepository: TeamRepository,
        private val teamMemberRepository: TeamMemberRepository,
    ) {
        // 테스트는 local 프로필로 떠서 db/dev의 시드 팀이 이미 있다. 전체 목록을 정확히 비교하려고 비운다 (테스트가 끝나면 롤백된다)
        @BeforeEach
        fun clearSeedTeams() {
            teamMemberRepository.deleteAllInBatch()
            teamRepository.deleteAllInBatch()
        }

        @Test
        fun `관리자 팀 목록을 상태로 걸러 조회한다`() {
            val pending = teamRepository.save(Team(IdGenerator.teamId(), "승인 대기 팀"))
            val approved = Team(IdGenerator.teamId(), "승인된 팀").also(Team::approve)
            teamRepository.save(approved)

            val rows = teamRepository.findAdminPage("PENDING", null, null, PageRequest.of(0, 20))
            val approvedRows = teamRepository.findAdminPage("APPROVED", null, null, PageRequest.of(0, 20))

            assertEquals(listOf(pending.id), rows.map(Team::id))
            assertEquals(listOf(approved.id), approvedRows.map(Team::id))
        }

        @Test
        fun `상태와 커서가 없으면 모든 팀을 최신 순으로 주고 커서 뒤로 이어진다`() {
            val older = teamRepository.save(team("먼저 만든 팀", "2026-12-01T00:00:01Z"))
            val newer = teamRepository.save(team("나중에 만든 팀", "2026-12-01T00:00:02Z").also(Team::approve))

            val first = teamRepository.findAdminPage(null, null, null, PageRequest.of(0, 20))
            val next = teamRepository.findAdminPage(null, newer.createdAt, newer.id, PageRequest.of(0, 20))

            assertEquals(listOf(newer.id, older.id), first.map(Team::id))
            assertEquals(listOf(older.id), next.map(Team::id))
        }

        private fun team(
            name: String,
            createdAt: String,
        ) = Team(IdGenerator.teamId(), name, initialCreatedAt = Instant.parse(createdAt))
    }
