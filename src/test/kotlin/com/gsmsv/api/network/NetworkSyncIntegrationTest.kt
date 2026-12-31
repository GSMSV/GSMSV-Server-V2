package com.gsmsv.api.network

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.infra.network.FakeNetworkInfraClient
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.domain.SyncStatus
import com.gsmsv.api.network.repository.HttpsDomainRepository
import com.gsmsv.api.network.repository.NetworkResyncState
import com.gsmsv.api.network.repository.NetworkResyncStateRepository
import com.gsmsv.api.network.repository.NetworkSyncLock
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.network.service.DomainService
import com.gsmsv.api.network.service.PortForwardService
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.repository.UserRepository
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.repository.VmRepository
import com.gsmsv.api.vm.service.VmService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// 서비스가 트랜잭션을 나눠 쓰므로 테스트 트랜잭션으로 감싸지 않고, 끝나면 직접 지운다
@Import(TestcontainersConfiguration::class)
// 주기 재전송이 끼어들면 Infra 호출 기록이 달라지므로 끈다
// 만료 스케줄러가 기동 직후 돌면 곧 만료되는 시험용 VM의 알림을 저장해 사용자를 지울 수 없으므로 끈다
@SpringBootTest(
    properties = [
        "gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q=",
        "gsmsv.network.resync.enabled=false",
        "gsmsv.lifecycle.scheduler-enabled=false",
    ],
)
@Tag("integration")
class NetworkSyncIntegrationTest
    @Autowired
    constructor(
        private val sessionLock: SessionAdvisoryLock,
        private val syncLock: NetworkSyncLock,
        private val portForwardService: PortForwardService,
        private val domainService: DomainService,
        private val portForwardRepository: PortForwardRepository,
        private val domainRepository: HttpsDomainRepository,
        private val vmRepository: VmRepository,
        private val userRepository: UserRepository,
        private val infra: FakeNetworkInfraClient,
        private val vmService: VmService,
        private val stateRepository: NetworkResyncStateRepository,
        private val dataSource: DataSource,
    ) {
        private val threads = Executors.newCachedThreadPool()
        private val vmIds = mutableListOf<String>()
        private val userIds = mutableListOf<String>()

        @AfterEach
        fun tearDown() {
            threads.shutdownNow()
            portForwardRepository.deleteAll()
            domainRepository.deleteAll()
            vmRepository.deleteAllById(vmIds)
            userRepository.deleteAllById(userIds)
            infra.reset()
        }

        @Test
        fun `같은 VM의 포트 차례는 앞 요청이 끝나야 오고 방화벽·다른 VM의 차례는 막지 않는다`() {
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            val first =
                threads.submit {
                    syncLock.withPorts(VM_ID) {
                        held.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
            assertTrue(held.await(10, TimeUnit.SECONDS))
            val same = threads.submit<Int> { syncLock.withPorts(VM_ID) { 1 } }

            assertEquals(1, threads.submit<Int> { syncLock.withFirewall(VM_ID) { 1 } }.get(10, TimeUnit.SECONDS))
            assertEquals(1, threads.submit<Int> { syncLock.withPorts("vm-a2b3c4d5e6f7") { 1 } }.get(10, TimeUnit.SECONDS))
            assertFalse(same.isDone)

            release.countDown()
            first.get(10, TimeUnit.SECONDS)
            assertEquals(1, same.get(10, TimeUnit.SECONDS))
        }

        @Test
        fun `작업이 예외로 끝나도 잠금이 풀리고 기다리지 않는 잠금은 다른 연결이 쥐고 있으면 넘어간다`() {
            assertFailsWith<IllegalStateException> { syncLock.withRoutes { error("반영 실패") } }
            assertEquals(1, threads.submit<Int> { syncLock.withRoutes { 1 } }.get(10, TimeUnit.SECONDS))

            var nested = true
            assertTrue(sessionLock.tryWithLock(LOCK_KEY) { nested = sessionLock.tryWithLock(LOCK_KEY) { } })
            assertFalse(nested)
            assertTrue(sessionLock.tryWithLock(LOCK_KEY) { })
        }

        @Test
        fun `다른 연결이 잠금을 쥐고 있으면 제한 시간까지만 기다리고 503으로 끝낸다`() {
            // 다른 서버를 흉내 내려고 이 서버의 줄을 함께 쓰지 않는 잠금 객체를 하나 더 만든다
            val otherServer = SessionAdvisoryLock(dataSource, Duration.ofSeconds(1))
            var ran = false

            syncLock.withPorts(VM_ID) {
                val error =
                    assertFailsWith<BusinessException> { otherServer.withLock("network:port-forwards:$VM_ID") { ran = true } }
                assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, error.errorCode)
            }

            assertFalse(ran)
            assertEquals(1, otherServer.withLock("network:port-forwards:$VM_ID") { 1 })
        }

        @Test
        fun `풀보다 많은 요청이 한꺼번에 와도 멈추지 않고 모두 차례로 반영한다`() {
            val vm = saveActiveVm()

            val requests =
                List(20) { threads.submit { portForwardService.create(vm, 8000 + it, PortForwardProtocol.TCP, null, null) } }
            requests.forEach { it.get(60, TimeUnit.SECONDS) }

            assertEquals(20, infra.currentPorts(vm.id).size)
            assertEquals((1..20).toList(), infra.portSyncCalls.map { it.ports.size })
            assertTrue(portForwardRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).all { it.syncStatus == SyncStatus.SYNCED })
        }

        @Test
        fun `포트 반영에 실패하면 추가는 지워지고 삭제는 그대로 남는다`() {
            val vm = saveActiveVm()
            portForwardService.create(vm, 8080, PortForwardProtocol.TCP, null, null)
            infra.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))
            val existing = portForwardRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).single()

            assertFailsWith<BusinessException> { portForwardService.create(vm, 9090, PortForwardProtocol.TCP, null, null) }
            assertFailsWith<BusinessException> { portForwardService.delete(vm, existing) }

            assertEquals(listOf(existing.id), portForwardRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).map { it.id })
        }

        @Test
        fun `도메인 반영에 실패하면 추가는 지워지고 수정은 이전 값으로 돌아간다`() {
            val vm = saveActiveVm()
            domainService.create(vm, "my-app", 8080)
            val domain = domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).single()
            infra.failWith(BusinessException(ErrorCode.GATEWAY_SYNC_FAILED))

            assertFailsWith<BusinessException> { domainService.create(vm, "second", 8080) }
            assertFailsWith<BusinessException> { domainService.update(domain, "renamed", 3000) }

            val current = domainRepository.findAllByVmIdOrderByCreatedAtAscIdAsc(vm.id).single()
            assertEquals("my-app", current.subdomain)
            assertEquals(8080, current.internalPort)
            assertEquals(SyncStatus.SYNCED, current.syncStatus)
        }

        @Test
        fun `다시 보낼 VM은 내부 IP가 있는 가동 중·만료 정지 VM이고 삭제를 시작한 VM은 빠진다`() {
            val active = saveActiveVm()
            val suspended = saveActiveVm { it.suspend() }
            val deleting = saveActiveVm { it.startDeleting() }

            val targets = vmService.networkVmIds()

            assertTrue(targets.containsAll(listOf(active.id, suspended.id)))
            assertFalse(deleting.id in targets)
        }

        @Test
        fun `재전송 기록은 한 행에 칸마다 따로 적는다`() {
            val at = Instant.parse("2026-12-01T00:00:00Z")
            val clear = { JdbcTemplate(dataSource).update("DELETE FROM network_resync_state") }

            clear()
            assertEquals(NetworkResyncState(), stateRepository.find())
            stateRepository.recordBootHandled("boot-1")
            assertEquals(NetworkResyncState("boot-1", null), stateRepository.find())
            stateRepository.recordFullSent(at)
            assertEquals(NetworkResyncState("boot-1", at), stateRepository.find())

            clear()
            stateRepository.recordFullSent(at)
            assertEquals(NetworkResyncState(null, at), stateRepository.find())
            stateRepository.recordFullSent(at.plusSeconds(1))
            stateRepository.recordBootHandled("boot-2")
            assertEquals(NetworkResyncState("boot-2", at.plusSeconds(1)), stateRepository.find())
        }

        private fun saveActiveVm(change: (Vm) -> Unit = {}): Vm {
            val userId = IdGenerator.userId()
            userRepository.saveAndFlush(
                User(id = userId, dataGsmId = "gsm-$userId", email = "$userId@example.com", name = "테스트 사용자"),
            )
            userIds += userId
            val vmId = IdGenerator.resourceId(ResourceType.VM)
            vmIds += vmId
            return vmRepository.saveAndFlush(
                Vm
                    .create(
                        id = vmId,
                        name = "테스트 VM",
                        purpose = null,
                        owner = Owner.User(userId),
                        image = "ubuntu-24.04",
                        vcpu = 2,
                        ramGb = 4,
                        ssdGb = 20,
                        initialUsername = "ubuntu",
                        initialPasswordEncrypted = "encrypted",
                        createdBy = userId,
                        expiresAt = Instant.now().plusSeconds(3600),
                    ).also {
                        // 내부 IP는 VM끼리 겹칠 수 없다 (uq_vms_internal_ip)
                        it.markActive("192.0.2.${22 + vmIds.size}")
                        change(it)
                    },
            )
        }

        private companion object {
            const val VM_ID = "vm-k3m9x2p7q4ta"

            // 서버가 쓰는 잠금 번호와 겹치지 않는 시험용 번호
            const val LOCK_KEY = 1L
        }
    }
