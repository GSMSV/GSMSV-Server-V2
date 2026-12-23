package com.gsmsv.api.audit

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.audit.domain.AuditActorType
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.domain.AuditLog
import com.gsmsv.api.audit.repository.AuditLogRepository
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.SystemActor
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageRequest
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class AuditLogPersistenceTest
    @Autowired
    constructor(
        private val recorder: AuditRecorder,
        private val repository: AuditLogRepository,
    ) {
        @Test
        fun `관리자 동작을 부가 정보와 함께 저장하고 다시 읽는다`() {
            recorder.record(
                AdminActor("user-a1b2c3d4e5f6"),
                AuditEventType.DATABASE_DELETED_RECOVER,
                "grn:team-4p8w2k9m1xza:db-k3m9x2p7q4ta",
                mapOf("original_owner" to "team-4p8w2k9m1xza"),
            )
            repository.flush()

            val saved = repository.findAll().single()
            assertEquals(AuditActorType.ADMIN, saved.actorType)
            assertEquals("team-4p8w2k9m1xza", saved.details["original_owner"])
        }

        @Test
        fun `시스템 주체는 주체 id 없이 저장된다`() {
            recorder.record(SystemActor, AuditEventType.DATABASE_DELETE, "grn:team-4p8w2k9m1xza:db-k3m9x2p7q4ta")
            repository.flush()

            val saved = repository.findAll().single()
            assertEquals(AuditActorType.SYSTEM, saved.actorType)
            assertNull(saved.actorId)
            assertEquals(emptyMap(), saved.details)
        }

        @Test
        fun `조건 없이 최신순으로 읽고 커서 뒤부터 이어 읽는다`() {
            val older = save(AuditEventType.VM_DELETE, VM_GRN, "2026-12-01T00:00:01Z")
            val newer = save(AuditEventType.VM_POWER, VM_GRN, "2026-12-01T00:00:02Z")

            val first = repository.findPage(null, null, null, null, null, PageRequest.of(0, 10))
            val next = repository.findPage(null, null, null, newer.createdAt, newer.id, PageRequest.of(0, 10))

            assertEquals(listOf(newer.id, older.id), first.map { it.id })
            assertEquals(listOf(older.id), next.map { it.id })
        }

        @Test
        fun `동작·주체·대상이 모두 맞는 기록만 읽는다`() {
            val hit = save(AuditEventType.VM_DELETE, VM_GRN, "2026-12-01T00:00:01Z")
            save(AuditEventType.VM_POWER, VM_GRN, "2026-12-01T00:00:02Z")
            save(AuditEventType.VM_DELETE, "$VM_GRN/snap-7qz3m8k2", "2026-12-01T00:00:03Z")

            val found = repository.findPage(AuditEventType.VM_DELETE, ADMIN_ID, VM_GRN, null, null, PageRequest.of(0, 10))

            assertEquals(listOf(hit.id), found.map { it.id })
        }

        private fun save(
            eventType: AuditEventType,
            target: String,
            createdAt: String,
        ): AuditLog =
            repository.saveAndFlush(
                AuditLog(
                    requestId = null,
                    actorType = AuditActorType.ADMIN,
                    actorId = ADMIN_ID,
                    eventType = eventType,
                    target = target,
                    createdAt = Instant.parse(createdAt),
                ),
            )

        private companion object {
            const val ADMIN_ID = "user-a1b2c3d4e5f6"
            const val VM_GRN = "grn:team-4p8w2k9m1xza:vm-k3m9x2p7q4ta"
        }
    }
