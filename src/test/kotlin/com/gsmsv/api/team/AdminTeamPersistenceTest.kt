package com.gsmsv.api.team

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.repository.TeamRepository
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageRequest
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class AdminTeamPersistenceTest
    @Autowired
    constructor(
        private val teamRepository: TeamRepository,
    ) {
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
    }
