package com.gsmsv.api.team

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.TeamRole
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.response.CursorPageRequest
import com.gsmsv.api.operation.domain.OperationStatus
import com.gsmsv.api.operation.repository.OperationRepository
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.team.domain.TeamMember
import com.gsmsv.api.team.domain.TeamStatus
import com.gsmsv.api.team.repository.TeamMemberRepository
import com.gsmsv.api.team.repository.TeamRepository
import com.gsmsv.api.team.service.AdminTeamService
import com.gsmsv.api.team.service.TeamApiService
import com.gsmsv.api.team.service.TeamDissolutionProcessor
import com.gsmsv.api.team.service.TeamDissolutionService
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.repository.UserRepository
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class TeamDissolutionPersistenceTest
    @Autowired
    constructor(
        private val teamRepository: TeamRepository,
        private val teamMemberRepository: TeamMemberRepository,
        private val userRepository: UserRepository,
        private val operationRepository: OperationRepository,
        private val dissolutionService: TeamDissolutionService,
        private val adminTeamService: AdminTeamService,
        private val teamApiService: TeamApiService,
        private val dissolutionProcessor: TeamDissolutionProcessor,
        private val entityManager: EntityManager,
    ) {
        @Test
        fun `거절된 팀은 해체 요청과 승인을 거쳐 해체됨이 된다`() {
            val team = dissolve(TeamStatus.REJECTED)

            assertEquals(TeamStatus.DISSOLVED, team.status)
            assertTrue(teamMemberRepository.findAllByTeamId(team.id).isEmpty())
        }

        @Test
        fun `해체된 팀은 관리자 목록에 팀장 없이 팀원 0명으로 나온다`() {
            val team = dissolve(TeamStatus.APPROVED)

            // 엔드포인트의 권한 선언 없이 서비스를 바로 부르므로 테스트가 심어 둔 요청 컨텍스트를 비운다
            RequestContextHolder.resetRequestAttributes()
            val page = adminTeamService.list(AdminActor(IdGenerator.userId()), null, CursorPageRequest(limit = 100))

            val row = page.items.single { it.id == team.id }
            assertNull(row.leader)
            assertEquals(0, row.memberCount)
        }

        @Test
        fun `거절된 팀은 해체 상태가 되면 상세에 거절 사유를 내지 않는다`() {
            val team = dissolve(TeamStatus.REJECTED)

            val detail = teamApiService.getTeamDetail(IdGenerator.userId(), team, emptyMap())

            assertNull(detail.rejectionReason)
            assertEquals("이름 확인 필요", team.rejectionReason)
        }

        @Test
        fun `승인된 팀은 해체 요청과 승인을 거쳐 해체됨이 된다`() {
            val team = dissolve(TeamStatus.APPROVED)

            assertEquals(TeamStatus.DISSOLVED, team.status)
        }

        private fun dissolve(initialStatus: TeamStatus): Team {
            val leaderId = IdGenerator.userId()
            val adminId = IdGenerator.userId()
            listOf(leaderId, adminId).forEach {
                userRepository.saveAndFlush(User(it, "datagsm-$it", "$it@example.com", "사용자"))
            }
            val team = teamRepository.saveAndFlush(newTeam(initialStatus))
            teamMemberRepository.saveAndFlush(TeamMember(IdGenerator.teamMemberId(), team.id, leaderId, TeamRole.LEADER))

            dissolutionService.request(UserActor(leaderId), team)
            entityManager.flush()
            val accepted = dissolutionService.approve(AdminActor(adminId), team.id)
            dissolutionProcessor.process(accepted.operation.id)
            entityManager.flush()
            entityManager.clear()

            val operation = operationRepository.findById(accepted.operation.id).orElseThrow()
            assertEquals(OperationStatus.SUCCEEDED, operation.status)
            val dissolved = teamRepository.findById(team.id).orElseThrow()
            val again =
                assertFailsWith<BusinessException> { dissolutionService.request(AdminActor(adminId), dissolved) }
            assertEquals(ErrorCode.CONFLICT, again.errorCode)
            return dissolved
        }

        private fun newTeam(status: TeamStatus) =
            Team(
                IdGenerator.teamId(),
                "해체할 팀",
                status,
                initialRejectionReason = "이름 확인 필요".takeIf { status == TeamStatus.REJECTED },
            )
    }
