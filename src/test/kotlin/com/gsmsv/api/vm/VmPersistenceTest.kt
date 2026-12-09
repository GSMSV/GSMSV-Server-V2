package com.gsmsv.api.vm

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.team.service.TeamVmUsage
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.repository.UserRepository
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.domain.VmPlacement
import com.gsmsv.api.vm.domain.VmStatus
import com.gsmsv.api.vm.repository.VmNodeSpecSum
import com.gsmsv.api.vm.repository.VmRepository
import com.gsmsv.api.vm.service.VmResourceReader
import com.gsmsv.api.vm.service.VmService
import com.gsmsv.api.vm.service.VmTeamUsageReader
import com.gsmsv.api.vm.service.VmUsage
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
@Transactional
class VmPersistenceTest
    @Autowired
    constructor(
        private val vmRepository: VmRepository,
        private val vmReader: VmResourceReader,
        private val vmService: VmService,
        private val teamUsageReader: VmTeamUsageReader,
        private val userRepository: UserRepository,
        private val entityManager: EntityManager,
    ) {
        @Test
        fun `저장한 VM을 id로 다시 꺼내고 소유자를 그대로 돌려준다`() {
            val creatorId = saveUser()
            val vm = saveVm(Owner.User(creatorId), creatorId)

            val found = vmReader.findById(vm.id)

            assertNotNull(found)
            assertEquals(Owner.User(creatorId), found.owner)
            assertEquals(ResourceType.VM, vmReader.type)
        }

        @Test
        fun `삭제 표시가 된 VM은 조회와 목록에서 빠진다`() {
            val creatorId = saveUser()
            val vm = saveVm(Owner.User(creatorId), creatorId)
            vm.markActive("192.0.2.5")
            vm.startDeleting()
            vm.markDeleted()
            vmRepository.saveAndFlush(vm)

            assertNull(vmReader.findById(vm.id))
            assertTrue(vmReader.findAllByOwners(listOf(Owner.User(creatorId))).isEmpty())
            assertNotNull(vmRepository.findById(vm.id).orElse(null))
        }

        @Test
        fun `소유자 목록으로 개인 VM과 팀 VM을 함께 거른다`() {
            val creatorId = saveUser()
            val teamId = IdGenerator.teamId()
            val mine = saveVm(Owner.User(creatorId), creatorId)
            val teams = saveVm(Owner.Team(teamId), creatorId)
            saveVm(Owner.Team(IdGenerator.teamId()), creatorId)

            val ids = vmReader.findAllByOwners(listOf(Owner.User(creatorId), Owner.Team(teamId))).map { it.id }

            assertEquals(setOf(mine.id, teams.id), ids.toSet())
        }

        @Test
        fun `팀 VM 사용량은 자원을 잡고 있는 VM의 사양 합계이고 실패·삭제된 VM은 세지 않는다`() {
            val creatorId = saveUser()
            val teamId = IdGenerator.teamId()
            saveVm(Owner.Team(teamId), creatorId, vcpu = 2, ramGb = 4, ssdGb = 20)
            saveVm(Owner.Team(teamId), creatorId, vcpu = 1, ramGb = 2, ssdGb = 10)
            saveVm(Owner.Team(teamId), creatorId, vcpu = 8, ramGb = 8, ssdGb = 80).also {
                it.markFailed()
                vmRepository.saveAndFlush(it)
            }
            saveVm(Owner.User(creatorId), creatorId, vcpu = 4, ramGb = 8, ssdGb = 30)

            assertEquals(TeamVmUsage(vcpu = 3, ramGib = 6, ssdGib = 30), teamUsageReader.readUsage(teamId))
            assertEquals(VmUsage(vcpu = 4, ramGib = 8, ssdGib = 30), vmService.personalUsage(creatorId))
        }

        @Test
        fun `만들지 못한 뒤 삭제를 시작한 VM은 삭제 중이어도 한도에 세지 않는다`() {
            val creatorId = saveUser()
            saveVm(Owner.User(creatorId), creatorId, vcpu = 1, ramGb = 2, ssdGb = 10)
            saveVm(Owner.User(creatorId), creatorId, vcpu = 4, ramGb = 8, ssdGb = 30).also {
                it.markFailed()
                it.startDeleting()
                vmRepository.saveAndFlush(it)
            }

            assertEquals(VmUsage(vcpu = 1, ramGib = 2, ssdGib = 10), vmService.personalUsage(creatorId))
        }

        @Test
        fun `로더가 읽은 뒤 다른 쪽이 바꾼 VM을 저장하면 덮어쓰지 않고 실패한다`() {
            val creatorId = saveUser()
            val stale = saveVm(Owner.User(creatorId), creatorId).also { it.markActive("198.51.100.60") }
            vmRepository.saveAndFlush(stale)
            // 로더가 트랜잭션 밖에서 읽은 것처럼 떼어 놓고, 그 사이 폴러가 사양을 맞춘다
            entityManager.detach(stale)
            vmRepository.findByIdAndDeletedAtIsNull(stale.id)!!.also {
                it.applySpec(vcpu = 4, ramGb = 4, ssdGb = 20)
                vmRepository.saveAndFlush(it)
            }

            stale.rename("새 이름")
            assertThrows<ObjectOptimisticLockingFailureException> { vmRepository.saveAndFlush(stale) }
        }

        @Test
        fun `노드별 대기 중인 사양 변경은 늘어나는 양만 더한다`() {
            val creatorId = saveUser()
            saveVm(
                Owner.User(creatorId),
                creatorId,
                vcpu = 2,
                ramGb = 4,
                ssdGb = 20,
                placement = VmPlacement("node-p1", 90_301, "198.51.100.71"),
            ).also {
                it.markActive()
                // vCPU는 줄이고 RAM·SSD는 늘린다
                it.requestResize(vcpu = 1, ramGb = 8, ssdGb = 30)
                vmRepository.saveAndFlush(it)
            }
            // 사양 변경이 없는 VM은 세지 않는다
            saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-p1", 90_302, "198.51.100.72"))

            assertEquals(
                VmNodeSpecSum("node-p1", 0, 4, 10),
                vmRepository.sumPendingIncreaseByNode().single { it.node == "node-p1" },
            )
        }

        @Test
        fun `노드별 할당 합계는 한도와 같은 기준으로 세고 실패·삭제된 VM과 노드를 모르는 VM은 뺀다`() {
            val creatorId = saveUser()
            val owner = Owner.User(creatorId)
            saveVm(owner, creatorId, vcpu = 2, ramGb = 4, ssdGb = 20, placement = VmPlacement("node-a1", 90_401, "198.51.100.151")).also {
                it.markActive()
                // 늘리는 사양 변경은 목표 값으로 센다
                it.requestResize(vcpu = 4, ramGb = 4, ssdGb = 20)
                vmRepository.saveAndFlush(it)
            }
            // 만드는 중인 VM도 센다
            saveVm(owner, creatorId, vcpu = 1, ramGb = 1, ssdGb = 10, placement = VmPlacement("node-a1", 90_402, "198.51.100.152"))
            saveVm(owner, creatorId, vcpu = 8, ramGb = 8, ssdGb = 80, placement = VmPlacement("node-a1", 90_403, "198.51.100.153")).also {
                it.markFailed()
                vmRepository.saveAndFlush(it)
            }
            saveVm(owner, creatorId, vcpu = 8, ramGb = 8, ssdGb = 80, placement = VmPlacement("node-a1", 90_404, "198.51.100.154")).also {
                it.markActive()
                it.startDeleting()
                it.markDeleted()
                vmRepository.saveAndFlush(it)
            }
            saveVm(owner, creatorId, vcpu = 2, ramGb = 2, ssdGb = 20, placement = VmPlacement("node-a2", 90_405, "198.51.100.155"))
            saveVm(owner, creatorId, vcpu = 16, ramGb = 16, ssdGb = 100)

            val allocated = vmService.allocatedByNode()

            assertEquals(VmUsage(vcpu = 5, ramGib = 5, ssdGib = 30), allocated["node-a1"])
            assertEquals(VmUsage(vcpu = 2, ramGib = 2, ssdGib = 20), allocated["node-a2"])
        }

        @Test
        fun `끝나지 않은 사양 변경은 자원마다 지금 값과 목표 값 중 큰 쪽으로 세고, 끝나면 실제 사양을 저장한다`() {
            val creatorId = saveUser()
            val vm =
                saveVm(Owner.User(creatorId), creatorId, vcpu = 2, ramGb = 4, ssdGb = 20).also {
                    it.markActive("198.51.100.50")
                    // vCPU는 줄이고 RAM·SSD는 늘린다
                    it.requestResize(vcpu = 1, ramGb = 8, ssdGb = 30)
                    vmRepository.saveAndFlush(it)
                }

            assertEquals(VmUsage(vcpu = 2, ramGib = 8, ssdGib = 30), vmService.personalUsage(creatorId))

            vm.applySpec(vcpu = 1, ramGb = 8, ssdGb = 30)
            vmRepository.saveAndFlush(vm)
            val saved = vmRepository.findByIdAndDeletedAtIsNull(vm.id)!!
            assertEquals(listOf(1, 8, 30), listOf(saved.vcpu, saved.ramGb, saved.ssdGb))
            assertEquals(null, saved.pendingRamGb)
            assertEquals(VmUsage(vcpu = 1, ramGib = 8, ssdGib = 30), vmService.personalUsage(creatorId))
        }

        @Test
        fun `라우트용 내부 IP 조회는 삭제 중인 VM을 뺀다`() {
            val creatorId = saveUser()
            val active = saveVm(Owner.User(creatorId), creatorId).also { it.markActive("198.51.100.60") }
            val deleting =
                saveVm(Owner.User(creatorId), creatorId).also {
                    it.markActive("198.51.100.61")
                    it.startDeleting()
                }
            vmRepository.saveAllAndFlush(listOf(active, deleting))

            assertEquals(mapOf(active.id to "198.51.100.60"), vmService.internalIpsOf(listOf(active.id, deleting.id)))
        }

        @Test
        fun `VM이 없는 소유자의 사용량은 0이다`() {
            assertEquals(TeamVmUsage(0, 0, 0), teamUsageReader.readUsage(IdGenerator.teamId()))
        }

        @Test
        fun `배치용 조회는 지워지지 않은 VM의 번호와 IP만 읽고 만드는 중인 VM 사양을 노드별로 더한다`() {
            val creatorId = saveUser()
            saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-t1", 90_001, "198.51.100.1"))
            saveVm(
                Owner.User(creatorId),
                creatorId,
                vcpu = 1,
                ramGb = 2,
                ssdGb = 10,
                placement = VmPlacement("node-t1", 90_002, "198.51.100.2"),
            )
            saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-t1", 90_003, "198.51.100.3")).also {
                it.markActive()
                it.startDeleting()
                it.markDeleted()
                vmRepository.saveAndFlush(it)
            }

            val vmids = vmRepository.findUsedVmids()
            val ips = vmRepository.findUsedInternalIps()
            assertTrue(vmids.containsAll(listOf(90_001, 90_002)) && 90_003 !in vmids)
            assertTrue(ips.containsAll(listOf("198.51.100.1", "198.51.100.2")) && "198.51.100.3" !in ips)
            assertEquals(
                VmNodeSpecSum("node-t1", 3, 6, 30),
                vmRepository.sumSpecByNode(setOf(VmStatus.CREATING)).single { it.node == "node-t1" },
            )
        }

        @Test
        fun `지워지지 않은 VM끼리 VM 번호나 내부 IP가 겹치면 저장하지 못한다`() {
            val creatorId = saveUser()
            saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-t2", 90_101, "198.51.100.101"))

            assertThrows<DataIntegrityViolationException> {
                saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-t2", 90_101, "198.51.100.102"))
            }
        }

        @Test
        fun `지워진 VM의 내부 IP는 다시 쓸 수 있다`() {
            val creatorId = saveUser()
            saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-t3", 90_201, "198.51.100.201")).also {
                it.markActive()
                it.startDeleting()
                it.markDeleted()
                vmRepository.saveAndFlush(it)
            }

            saveVm(Owner.User(creatorId), creatorId, placement = VmPlacement("node-t3", 90_202, "198.51.100.201"))
        }

        private fun saveUser(): String {
            val id = IdGenerator.userId()
            userRepository.saveAndFlush(
                User(id = id, dataGsmId = "gsm-$id", email = "$id@example.com", name = "테스트 사용자"),
            )
            return id
        }

        private fun saveVm(
            owner: Owner,
            createdBy: String,
            vcpu: Int = 2,
            ramGb: Int = 4,
            ssdGb: Int = 20,
            placement: VmPlacement? = null,
        ): Vm =
            vmRepository.saveAndFlush(
                Vm.create(
                    id = IdGenerator.resourceId(ResourceType.VM),
                    name = "테스트 VM",
                    purpose = null,
                    owner = owner,
                    image = "ubuntu-24.04",
                    vcpu = vcpu,
                    ramGb = ramGb,
                    ssdGb = ssdGb,
                    initialUsername = "ubuntu",
                    initialPasswordEncrypted = "encrypted",
                    createdBy = createdBy,
                    expiresAt = Instant.now().plusSeconds(3600),
                    placement = placement,
                ),
            )
    }
