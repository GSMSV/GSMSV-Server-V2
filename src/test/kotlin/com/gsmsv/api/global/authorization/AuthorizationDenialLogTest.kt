package com.gsmsv.api.global.authorization

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals

class AuthorizationDenialLogTest {
    private val teamVm = FakeResource("vm-k3m9x2p7q4ta", Owner.Team(TEAM))
    private val otherTeamVm = FakeResource("vm-a2b3c4d5e6f7", Owner.Team(OTHER_TEAM))
    private val myVm = FakeResource("vm-m4n5p6q7r8s9", Owner.User(ME))
    private val reader = FakeResourceReader(teamVm, otherTeamVm, myVm)
    private val teamVmGrn = "grn:$TEAM:${teamVm.id}"

    private val loader =
        ServiceResourceLoader(
            AuthorizationPolicy(FakeTeamMembershipReader(mapOf(TEAM to mapOf(ME to TeamRole.MEMBER)))),
            AuthorizationAuditLogger(),
        )

    private val logger = LoggerFactory.getLogger(AuthorizationAuditLogger.AUDIT_LOGGER_NAME) as Logger
    private val appender = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun attachAppender() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun detachAppender() {
        logger.detachAppender(appender)
    }

    private fun assertDenied(
        errorCode: ErrorCode,
        expectedLog: String,
        block: () -> Unit,
    ) {
        assertEquals(errorCode, assertThrows<BusinessException> { block() }.errorCode)
        assertEquals(listOf(expectedLog), appender.list.map { it.formattedMessage })
    }

    @Test
    fun `없는 자원의 404는 RESOURCE_NOT_FOUND로 남긴다`() {
        val grn = "grn:$TEAM:vm-z9y8x7w6v5t4"
        assertDenied(
            ErrorCode.RESOURCE_NOT_FOUND,
            "actor=user:$ME action=VIEW target=$grn decision=NotFound status=404 reason=RESOURCE_NOT_FOUND",
        ) { loader.load(UserActor(ME), grn, Action.VIEW, reader) }
    }

    @Test
    fun `소유자 칸이 틀린 GRN의 404는 관리자여도 OWNER_MISMATCH로 남긴다`() {
        val forged = "grn:$ME:${teamVm.id}"
        assertDenied(
            ErrorCode.RESOURCE_NOT_FOUND,
            "actor=admin:$ME action=VIEW target=$forged decision=NotFound status=404 reason=OWNER_MISMATCH",
        ) { loader.load(AdminActor(ME), forged, Action.VIEW, reader) }
    }

    @Test
    fun `관계없는 자원의 404는 NO_RELATION으로 남긴다`() {
        val grn = "grn:$OTHER_TEAM:${otherTeamVm.id}"
        assertDenied(
            ErrorCode.RESOURCE_NOT_FOUND,
            "actor=user:$ME action=DELETE target=$grn decision=NotFound status=404 reason=NO_RELATION",
        ) { loader.load(UserActor(ME), grn, Action.DELETE, reader) }
    }

    @Test
    fun `역할이 모자란 403은 필요한 범위와 역할을 함께 남긴다`() {
        assertDenied(
            ErrorCode.ACCESS_DENIED,
            "actor=user:$ME action=DELETE target=$teamVmGrn " +
                "decision=Forbidden(required=LEADER_OR_DEVOPS, actorRole=MEMBER) status=403 reason=ROLE_LACKS_ACTION",
        ) { loader.load(UserActor(ME), teamVmGrn, Action.DELETE, reader) }
    }

    @Test
    fun `볼 수 없는 소유자로 좁힌 목록의 404도 남긴다`() {
        assertDenied(
            ErrorCode.RESOURCE_NOT_FOUND,
            "actor=user:$ME action=VIEW target=list:vm:$OTHER_TEAM decision=NotFound status=404 reason=NO_RELATION",
        ) { loader.listVisible(UserActor(ME), reader, Owner.Team(OTHER_TEAM)) }
    }

    @Test
    fun `하위 자원 로더를 거친 부모의 거부는 한 번만 남긴다`() {
        val snapshot = FakeSubResource("snap-a1b2c3d4", teamVm.id)
        assertDenied(
            ErrorCode.ACCESS_DENIED,
            "actor=user:$ME action=SNAPSHOT target=$teamVmGrn " +
                "decision=Forbidden(required=LEADER_OR_DEVOPS, actorRole=MEMBER) status=403 reason=ROLE_LACKS_ACTION",
        ) {
            SubResourceLoader(loader)
                .load(UserActor(ME), teamVmGrn, snapshot.id, Action.SNAPSHOT, reader, FakeSubResourceReader(snapshot))
        }
    }

    @Test
    fun `형식이 틀린 GRN은 400이고 입력을 로그에 남기지 않는다`() {
        val injected = "$teamVmGrn\nactor=admin:$ME"
        assertEquals(
            ErrorCode.INVALID_GRN,
            assertThrows<BusinessException> { loader.load(UserActor(ME), injected, Action.VIEW, reader) }.errorCode,
        )
        assertEquals(0, appender.list.size)
    }

    @Test
    fun `허용되면 거부 로그를 남기지 않는다`() {
        loader.load(UserActor(ME), teamVmGrn, Action.VIEW, reader)
        loader.load(UserActor(ME), "grn:$ME:${myVm.id}", Action.DELETE, reader)
        loader.load(SystemActor, teamVmGrn, Action.DELETE, reader)
        loader.listVisible(UserActor(ME), reader, Owner.Team(TEAM))
        assertEquals(0, appender.list.size)

        loader.load(AdminActor(ME), teamVmGrn, Action.VIEW, reader)
        assertEquals(
            listOf("actor=admin:$ME action=VIEW target=$teamVmGrn decision=AllowAsAdmin"),
            appender.list.map { it.formattedMessage },
        )
    }
}
