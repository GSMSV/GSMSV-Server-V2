package com.gsmsv.api.network.service

import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.infra.network.FirewallSyncResult
import com.gsmsv.api.infra.network.HttpsRoute
import com.gsmsv.api.infra.network.NetworkInfraClient
import com.gsmsv.api.infra.network.PortSyncResult
import com.gsmsv.api.infra.network.RouteSyncResult
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.network.config.HttpsDomainProperties
import com.gsmsv.api.network.config.PortForwardProperties
import com.gsmsv.api.network.domain.HttpsDomain
import com.gsmsv.api.network.domain.PortForward
import com.gsmsv.api.network.domain.PortForwardKind
import com.gsmsv.api.network.domain.PortForwardProtocol
import com.gsmsv.api.network.repository.FirewallRuleRepository
import com.gsmsv.api.network.repository.HttpsDomainRepository
import com.gsmsv.api.network.repository.NetworkSyncLock
import com.gsmsv.api.network.repository.PortForwardRepository
import com.gsmsv.api.network.repository.VmFirewallRepository
import com.gsmsv.api.operation.domain.Operation
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.repository.VmRepository
import com.gsmsv.api.vm.service.VmDeletionService
import com.gsmsv.api.vm.service.VmDeletionStarter
import com.gsmsv.api.vm.service.VmOperationGuard
import com.gsmsv.api.vm.service.VmService
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.Optional
import java.util.function.Supplier
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 실제 `@Transactional` 프록시로 돌려, DB 작업은 트랜잭션 안에서 하고 Infra는 모두 트랜잭션 밖에서 부르는지 본다 (#270).
 * 트랜잭션 관리자는 DB 없이 시작·커밋·되돌리기만 적는다
 */
class NetworkSyncTransactionTest {
    private val events = mutableListOf<String>()
    private val rows = mutableListOf<PortForward>()
    private val domains = mutableListOf<HttpsDomain>()
    private val vm = vm()
    private var failure: BusinessException? = null

    private val ports =
        mockk<PortForwardRepository> {
            every { countByVmIdAndKind(any(), any()) } returns 0
            every { findUsedExternalPorts(any()) } returns emptyList()
            every { findAllByVmIdOrderByCreatedAtAscIdAsc(any()) } answers { inTransaction { rows.toList() } }
            every { saveAndFlush(any<PortForward>()) } answers { inTransaction { firstArg<PortForward>().also { rows += it } } }
            every { saveAllAndFlush(any<List<PortForward>>()) } answers {
                inTransaction { firstArg<List<PortForward>>().also { rows += it } }
            }
            every { deleteAllById(any()) } answers { inTransaction { rows.removeIf { it.id in firstArg<Iterable<String>>() } } }
            every { deleteById(any()) } answers { inTransaction { rows.removeIf { it.id == firstArg<String>() } } }
        }
    private val domainRepository =
        mockk<HttpsDomainRepository> {
            every { countByVmId(any()) } returns 0
            every { existsBySubdomain(any()) } returns false
            every { findAllByVmIdOrderByCreatedAtAscIdAsc(any()) } answers { inTransaction { domains.toList() } }
            every { findAllByOrderByCreatedAtAscIdAsc() } answers { inTransaction { domains.toList() } }
            every { saveAndFlush(any<HttpsDomain>()) } answers {
                inTransaction { firstArg<HttpsDomain>().also { if (it !in domains) domains += it } }
            }
            every { deleteById(any()) } answers { inTransaction { domains.removeIf { it.id == firstArg<String>() } } }
        }
    private val firewallRules =
        mockk<FirewallRuleRepository> {
            every { findAllByVmIdOrderByCreatedAtAscIdAsc(any()) } answers { inTransaction { emptyList() } }
        }
    private val firewalls = mockk<VmFirewallRepository> { every { findById(any()) } answers { inTransaction { Optional.empty() } } }
    private val vmService =
        mockk<VmService> { every { internalIpsOf(any()) } answers { firstArg<Collection<String>>().associateWith { VM_IP } } }
    private val network =
        mockk<NetworkInfraClient> {
            every { syncVmPorts(any(), any(), any()) } answers {
                infra("ports")
                PortSyncResult(applied = true)
            }
            every { syncVmFirewall(any(), any(), any()) } answers {
                infra("firewall")
                FirewallSyncResult(applied = true)
            }
            every { syncHttpsRoutes(any<List<HttpsRoute>>()) } answers {
                infra("routes")
                RouteSyncResult(applied = true)
            }
        }
    private val vmInfra =
        mockk<VmInfraClient> {
            every { deleteVm(any(), any()) } answers {
                infra("deleteVm")
                null
            }
        }
    private val operationService =
        mockk<OperationService>(relaxed = true) {
            every { hasUnfinished(any(), any()) } returns false
            every { register(OperationType.VM_DELETE, any(), any()) } answers { inTransaction { operation() } }
            every { current(any()) } answers { operation() }
        }
    private val vmRepository =
        mockk<VmRepository> { every { saveAndFlush(any<Vm>()) } answers { inTransaction { firstArg() } } }

    private lateinit var context: AnnotationConfigApplicationContext

    @BeforeEach
    fun setUp() {
        val portProperties = PortForwardProperties(publicHost = "vm.example.com", customPortMin = 40000, customPortMax = 40009)
        val domainProperties = HttpsDomainProperties(baseDomain = "example.com")
        val policy =
            mockk<DefaultPortPolicy> {
                every { allocate(any(), any()) } answers {
                    secondArg<List<PortForwardKind>>().mapIndexed { i, kind -> DefaultPortForward(kind, 20000 + i, 22) }
                }
            }
        val lock = NetworkSyncLock(SessionAdvisoryLock(mockk<DataSource>(relaxed = true)))
        context =
            AnnotationConfigApplicationContext().apply {
                register(TransactionConfig::class.java)
                registerBean("transactionManager", PlatformTransactionManager::class.java, Supplier { RecordingTransactionManager(events) })
                registerBean(PortForwardStore::class.java, Supplier { PortForwardStore(ports, vmService, portProperties, policy) })
                registerBean(DomainStore::class.java, Supplier { DomainStore(domainRepository, vmService, domainProperties) })
                registerBean(
                    PortForwardService::class.java,
                    Supplier { PortForwardService(getBean(PortForwardStore::class.java), lock, network, portProperties) },
                )
                registerBean(
                    DomainService::class.java,
                    Supplier { DomainService(getBean(DomainStore::class.java), lock, network, domainProperties) },
                )
                registerBean(FirewallRuleStore::class.java, Supplier { FirewallRuleStore(firewallRules, firewalls, vmService) })
                registerBean(
                    FirewallRuleService::class.java,
                    Supplier { FirewallRuleService(getBean(FirewallRuleStore::class.java), lock, network) },
                )
                registerBean(
                    VmDeletionStarter::class.java,
                    Supplier {
                        VmDeletionStarter(
                            vmRepository,
                            mockk<VmOperationGuard>(relaxed = true),
                            operationService,
                            mockk<AuditRecorder>(relaxed = true),
                        )
                    },
                )
                registerBean(
                    VmDeletionService::class.java,
                    Supplier {
                        VmDeletionService(
                            getBean(VmDeletionStarter::class.java),
                            operationService,
                            getBean(PortForwardService::class.java),
                            getBean(DomainService::class.java),
                            vmInfra,
                        )
                    },
                )
                refresh()
            }
    }

    @AfterEach
    fun tearDown() = context.close()

    @Test
    fun `포트 추가·복원·삭제는 커밋한 뒤 트랜잭션 밖에서 반영한다`() {
        val service = context.getBean(PortForwardService::class.java)

        service.create(vm, 8080, PortForwardProtocol.TCP, null, null)
        assertEquals(listOf("begin", "commit", "infra:ports", "begin", "commit"), events)
        events.clear()

        service.restoreDefaults(vm)
        assertEquals(listOf("begin", "commit", "infra:ports", "begin", "commit"), events)
        events.clear()

        service.delete(vm, rows.first())
        // 뺀 상태 읽기 → 반영 → 삭제 → 반영 상태 기록
        assertEquals(listOf("begin", "commit", "infra:ports", "begin", "commit", "begin", "commit"), events)
    }

    @Test
    fun `포트 반영이 실패하면 새 트랜잭션에서 저장한 것만 되돌린다`() {
        failure = BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)

        assertFailsWith<BusinessException> {
            context.getBean(PortForwardService::class.java).create(vm, 8080, PortForwardProtocol.TCP, null, null)
        }

        assertEquals(listOf("begin", "commit", "infra:ports", "begin", "commit"), events)
        assertEquals(emptyList(), rows)
    }

    @Test
    fun `도메인 연결·수정·삭제·재전송은 커밋한 뒤 트랜잭션 밖에서 반영한다`() {
        val service = context.getBean(DomainService::class.java)

        service.create(vm, "my-app", 8080)
        service.update(domains.single(), null, 3000)
        service.resyncRoutes()
        assertEquals(List(3) { listOf("begin", "commit", "infra:routes", "begin", "commit") }.flatten(), events)
        events.clear()

        service.delete(domains.single())
        assertEquals(listOf("begin", "commit", "infra:routes", "begin", "commit", "begin", "commit"), events)
    }

    @Test
    fun `재전송은 DB를 읽은 트랜잭션을 끝낸 뒤 보내고, 삭제를 시작한 VM은 보내지 않는다`() {
        val portForwards = context.getBean(PortForwardService::class.java)
        val firewall = context.getBean(FirewallRuleService::class.java)

        portForwards.resync(vm.id)
        firewall.resync(vm.id)
        assertEquals(listOf("begin", "commit", "infra:ports", "begin", "commit", "begin", "commit", "infra:firewall"), events)
        events.clear()

        // 삭제 중·지워짐·내부 IP 없음은 모두 여기서 빠진다. 회수한 포트를 다시 열지 않는다
        every { vmService.internalIpsOf(any()) } returns emptyMap()
        portForwards.resync(vm.id)
        firewall.resync(vm.id)
        assertEquals(emptyList(), events.filter { it.startsWith("infra") })
    }

    @Test
    fun `VM 삭제는 시작을 커밋한 뒤 회수하고 지우기를 맡긴다`() {
        context.getBean(VmDeletionService::class.java).beginDeletion(UserActor(USER_ID), vm, "vm")

        assertEquals(listOf("begin", "commit", "infra:ports"), events.take(3))
        assertEquals(listOf("infra:ports", "infra:routes", "infra:deleteVm"), events.filter { it.startsWith("infra") })
    }

    @Test
    fun `만료 처리·팀 해체처럼 바깥 트랜잭션 안에서 시작하면 Infra를 부르지 않는다`() {
        val service = context.getBean(VmDeletionService::class.java)

        TransactionTemplate(context.getBean(PlatformTransactionManager::class.java)).executeWithoutResult {
            service.beginExpiryDeletion(vm)
        }

        assertEquals(listOf("begin", "commit"), events)
    }

    @Test
    fun `바깥 트랜잭션 안에서 바꾸려 하면 저장하기 전에 실패한다`() {
        assertFailsWith<IllegalStateException> {
            TransactionTemplate(context.getBean(PlatformTransactionManager::class.java)).executeWithoutResult {
                context.getBean(DomainService::class.java).create(vm, "my-app", 8080)
            }
        }

        assertEquals(emptyList(), domains)
        assertEquals(emptyList(), events.filter { it.startsWith("infra") })
    }

    private fun infra(name: String) {
        check(!TransactionSynchronizationManager.isActualTransactionActive()) { "트랜잭션 안에서 Infra를 불렀다: $name" }
        events += "infra:$name"
        failure?.let { throw it }
    }

    private fun <T> inTransaction(block: () -> T): T {
        check(TransactionSynchronizationManager.isActualTransactionActive()) { "트랜잭션 밖에서 DB를 썼다" }
        return block()
    }

    private fun operation() = Operation("op-7w8k9q0p1a2s", OperationType.VM_DELETE, "grn:$USER_ID:${vm.id}", vm.owner, USER_ID, NOW)

    private fun vm(): Vm =
        Vm
            .create(
                id = "vm-k3m9x2p7q4ta",
                name = "vm",
                purpose = null,
                owner = Owner.User(USER_ID),
                image = "ubuntu-24.04",
                vcpu = 2,
                ramGb = 4,
                ssdGb = 20,
                initialUsername = "ubuntu",
                initialPasswordEncrypted = "encrypted",
                createdBy = USER_ID,
                expiresAt = NOW,
            ).also { it.markActive(VM_IP) }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    class TransactionConfig

    private class RecordingTransactionManager(
        private val events: MutableList<String>,
    ) : AbstractPlatformTransactionManager() {
        override fun doGetTransaction(): Any = Any()

        override fun isExistingTransaction(transaction: Any): Boolean = TransactionSynchronizationManager.isActualTransactionActive()

        override fun doBegin(
            transaction: Any,
            definition: TransactionDefinition,
        ) {
            events += "begin"
        }

        override fun doCommit(status: DefaultTransactionStatus) {
            events += "commit"
        }

        override fun doRollback(status: DefaultTransactionStatus) {
            events += "rollback"
        }

        override fun doSetRollbackOnly(status: DefaultTransactionStatus) = Unit
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val VM_IP = "192.0.2.23"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
    }
}
