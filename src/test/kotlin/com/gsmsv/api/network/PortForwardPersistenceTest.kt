package com.gsmsv.api.network

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.repository.UserRepository
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.repository.VmRepository
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class PortForwardPersistenceTest
    @Autowired
    constructor(
        private val repository: PortForwardRepository,
        private val advisoryLock: AdvisoryLock,
        private val vmRepository: VmRepository,
        private val userRepository: UserRepository,
    ) {
        @Test
        fun `외부 포트는 다른 VM이어도 전체에서 하나만 저장되고 위반 메시지에 인덱스 이름이 든다`() {
            val creatorId = saveUser()
            val first = saveVm(creatorId)
            val second = saveVm(creatorId)
            repository.saveAndFlush(custom(first.id, 40001))

            val error =
                assertFailsWith<DataIntegrityViolationException> {
                    repository.saveAndFlush(custom(second.id, 40001))
                }
            // 서비스가 이 이름으로 409 CONFLICT를 가린다
            assertTrue(
                generateSequence<Throwable>(error) { it.cause }.any { it.message?.contains("uq_port_forwards_external_port") == true },
            )
        }

        @Test
        fun `기본 포트는 종류마다 VM당 하나지만 커스텀은 여러 개 둘 수 있다`() {
            val vm = saveVm(saveUser())
            repository.saveAndFlush(PortForward.createDefault(newId(), vm.id, PortForwardKind.SSH, 20022, 22))
            repository.saveAndFlush(custom(vm.id, 40001))
            repository.saveAndFlush(custom(vm.id, 40002))

            assertFailsWith<DataIntegrityViolationException> {
                repository.saveAndFlush(PortForward.createDefault(newId(), vm.id, PortForwardKind.SSH, 20023, 22))
            }
        }

        @Test
        fun `VM별 목록과 커스텀 개수는 그 VM의 것만 센다`() {
            val creatorId = saveUser()
            val vm = saveVm(creatorId)
            val other = saveVm(creatorId)
            repository.saveAndFlush(custom(vm.id, 40002, Instant.parse("2026-11-02T00:00:00Z")))
            repository.saveAndFlush(
                PortForward.createDefault(newId(), vm.id, PortForwardKind.SSH, 20022, 22, Instant.parse("2026-11-01T00:00:00Z")),
            )
            repository.saveAndFlush(custom(other.id, 40003))

            assertEquals(1, repository.countByVmIdAndKind(vm.id, PortForwardKind.CUSTOM))
            assertEquals(listOf(20022, 40002), repository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).map { it.externalPort })
        }

        @Test
        fun `후보 가운데 이미 쓰는 외부 포트만 돌려준다`() {
            val vm = saveVm(saveUser())
            repository.saveAndFlush(custom(vm.id, 40001))
            repository.saveAndFlush(custom(vm.id, 40005))

            assertEquals(setOf(40005), repository.findUsedExternalPorts(listOf(40002, 40005, 40009)).toSet())
        }

        @Test
        fun `VM의 포트 기록을 모두 지우면 외부 포트를 다시 쓸 수 있다`() {
            val creatorId = saveUser()
            val vm = saveVm(creatorId)
            repository.saveAndFlush(custom(vm.id, 40001))

            repository.deleteAllByVmId(vm.id)
            repository.flush()

            repository.saveAndFlush(custom(saveVm(creatorId).id, 40001))
        }

        @Test
        fun `포트 잠금은 같은 트랜잭션에서 다시 잡아도 막히지 않는다`() {
            advisoryLock.lock("network:port-forwards:vm-k3m9x2p7q4ta")
            advisoryLock.lock("network:port-forwards:vm-k3m9x2p7q4ta")
        }

        private fun custom(
            vmId: String,
            externalPort: Int,
            createdAt: Instant = Instant.now(),
        ) = PortForward.createCustom(newId(), vmId, externalPort, 8080, PortForwardProtocol.TCP, "203.0.113.0/24", "개발용", createdAt)

        private fun newId() = IdGenerator.subResourceId(SubResourceType.PORT_FORWARD)

        private fun saveUser(): String {
            val id = IdGenerator.userId()
            userRepository.saveAndFlush(
                User(id = id, dataGsmId = "gsm-$id", email = "$id@example.com", name = "테스트 사용자"),
            )
            return id
        }

        private fun saveVm(creatorId: String): Vm =
            vmRepository.saveAndFlush(
                Vm.create(
                    id = IdGenerator.resourceId(ResourceType.VM),
                    name = "테스트 VM",
                    purpose = null,
                    owner = Owner.User(creatorId),
                    image = "ubuntu-24.04",
                    vcpu = 2,
                    ramGb = 4,
                    ssdGb = 20,
                    initialUsername = "ubuntu",
                    initialPasswordEncrypted = "encrypted",
                    createdBy = creatorId,
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
    }
